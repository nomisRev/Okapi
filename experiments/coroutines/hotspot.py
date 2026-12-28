"""Compare whole-response code shapes against the cleanup and inlining experiments."""
from pathlib import Path
import sys
import tempfile

import inline

VARIANTS = ["base", "reference", "direct", "split", "all"]
READERS = ["base", "tail", "reader", "local", "split"]


def candidate(source, name):
    original = "    exchange(request) { it.copy(body = it.body.whole(Long.MAX_VALUE)) }"
    if name == "reference":
        source = inline.replace(source, original, "    exchange(request, ::readWhole)")
        return inline.replace(source, "private class Recorded(val handler: HttpHandler)", """private class Recorded(val handler: HttpHandler)

private suspend fun readWhole(response: Response): Response =
  if (response.body is Content.Stream) readStream(response) else response

private suspend fun readStream(response: Response): Response =
  response.copy(body = response.body.whole(Long.MAX_VALUE))""")
    if name == "reader":
        source = candidate(source, "split")
        source = inline.replace(source, """  suspend inline fun hand(response: Response): Response =
    response.copy(body = handed(response.body))""", """  suspend fun <A> read(response: Response, block: suspend (Response) -> A): A =
    if (response.body is Content.Stream) readStream(response, block) else block(response.copy())

  private suspend fun <A> readStream(response: Response, block: suspend (Response) -> A): A =
    block(response.copy(body = handed(response.body)))""")
        for send in ["wire.handler(request)", "send(wire.handler)"]:
            source = inline.replace(source, f"read(exchange.hand({send}))", f"exchange.read({send}, read)")
        return source
    if name == "local":
        source = candidate(source, "tail")
        for send in ["wire.handler(request)", "send(wire.handler)"]:
            source = inline.replace(source,
                "    runExchange { exchange -> read(exchange.hand(" + send + ", whole = false)) }",
                """    runExchange { exchange ->
      val response = """ + send + """
      read(exchange.hand(response, whole = false))
    }""")
        return source
    if name == "tail":
        source = candidate(source, "split")
        start = source.index("  suspend inline fun hand(")
        end = source.index("  /**\n   * A collection", start)
        source = source[:start] + """  /** Keep bytes on the direct path. Only a stream needs a suspended read or a guard. */
  suspend fun hand(response: Response, whole: Boolean): Response =
    when (val body = response.body) {
      is Content.Stream -> handStream(response, body, whole)
      else -> response.copy()
    }

  private suspend fun handStream(response: Response, body: Content.Stream, whole: Boolean): Response {
    // A middleware can return a stream of its own. Guard it once, just like one from the engine.
    val guarded = if (mutex.withLock { opened.any { it.guarded === body } }) body else own(body)
    return response.copy(body = if (whole) guarded.whole(Long.MAX_VALUE) else guarded)
  }

""" + source[end:]
        source = inline.replace(source, """    runExchange { exchange ->
      val response = wire.handler(request)
      if (response.body is Content.Stream) exchange.readStream(response) else response.copy()
    }""", "    runExchange { exchange -> exchange.hand(wire.handler(request), whole = true) }")
        for send in ["wire.handler(request)", "send(wire.handler)"]:
            source = inline.replace(source, f"read(exchange.hand({send}))",
                                    f"read(exchange.hand({send}, whole = false))")
        return source
    if name == "split":
        source = candidate(source, "direct")
        source = inline.replace(source, "  suspend fun readStream(response: Response)", """  suspend inline fun hand(response: Response): Response =
    response.copy(body = handed(response.body))

  suspend fun readStream(response: Response)""")
        source = inline.replace(source, " = exchange({ it(request) }, read)", """ =
    runExchange { exchange -> read(exchange.hand(wire.handler(request))) }""")
        return inline.replace(source, """    runExchange { exchange ->
      val response = send(wire.handler)
      read(response.copy(body = exchange.handed(response.body)))
    }""", """    runExchange { exchange -> read(exchange.hand(send(wire.handler))) }""")
    assert name == "direct"
    source = inline.replace(source, original, """    runExchange { exchange ->
      val response = wire.handler(request)
      if (response.body is Content.Stream) exchange.readStream(response) else response.copy()
    }""")
    source = inline.replace(source, "  /** What the block gets.", """  suspend fun readStream(response: Response): Response =
    response.copy(body = handed(response.body).whole(Long.MAX_VALUE))

  /** What the block gets.""")
    return inline.replace(source, """read: suspend (Response) -> A): A {
    val exchange = Exchange()
    val result = try {
      withContext(exchange) {
        val response = send(wire.handler)
        read(response.copy(body = exchange.handed(response.body)))
      }""", """read: suspend (Response) -> A): A =
    runExchange { exchange ->
      val response = send(wire.handler)
      read(response.copy(body = exchange.handed(response.body)))
    }

  private suspend inline fun <A> runExchange(crossinline call: suspend (Exchange) -> A): A {
    val exchange = Exchange()
    val result = try {
      withContext(exchange) { call(exchange) }""")


def prepare(work, names):
    for name in names:
        print(name, flush=True)
        edit = None if name in inline.PROFILES else lambda src: candidate(src, name)
        inline.prepare(work, name, edit)


def bench(work, variants=VARIANTS, folder="handlers"):
    logs = work / folder
    logs.mkdir(exist_ok=True)
    for i in range(len(variants)):
        # Rotate by two places. Each variant runs in each position once.
        start = (i * 2) % len(variants)
        for name in variants[start:] + variants[:start]:
            print(i, name, flush=True)
            for mode in ["steady", "typed"]:
                inline.run(work / name, mode, logs / f"{name}-{mode}-{i}.log")
    for i, order in enumerate([variants, reversed(variants)]):
        for name in order:
            inline.run(work / name, "original", logs / f"{name}-paths-{i}.log")


def jit(work, variants=VARIANTS, folder="handlers"):
    for name in variants:
        for mode in ["steady", "typed"]:
            log = work / folder / f"{name}-{mode}-jit"
            inline.run(work / name, mode, log.with_suffix(".log"), [
                "-XX:+UnlockDiagnosticVMOptions", "-XX:+LogCompilation",
                "-XX:LogFile=" + str(log.with_suffix(".xml")),
            ])
            inline.decisions(log.with_suffix(".xml"))


def summary(work, variants=VARIANTS, folder="handlers"):
    from statistics import median
    logs = work / folder
    for name in variants:
        print(name)
        rows = {}
        for i in range(len(variants)):
            for mode in ["steady", "typed"]:
                for line in (logs / f"{name}-{mode}-{i}.log").read_text().splitlines():
                    if line.startswith("steady "):
                        _, trace, interval, wall, cpu, size = line.split()
                        rows.setdefault((mode, trace, interval), []).append(tuple(map(float, (wall, cpu, size))))
        assert len(rows) == 12
        for key, values in rows.items():
            assert len(values) == len(variants)
            print(*key, *(f"{median(x):.1f} [{min(x):.1f}, {max(x):.1f}]" for x in zip(*values)))
        for i in range(2):
            lines = (logs / f"{name}-paths-{i}.log").read_text().splitlines()
            print("paths", i, [s.split() for s in lines if s.startswith(("memory-yield ", "read-yield ", "block "))])


if __name__ == "__main__":
    if sys.argv[1:] == ["prepare"]:
        (inline.ROOT / "build").mkdir(exist_ok=True)
        work = Path(tempfile.mkdtemp(prefix="hotspot-", dir=inline.ROOT / "build"))
        print(work, flush=True)
        prepare(work, VARIANTS)
    elif len(sys.argv) == 3 and sys.argv[1] == "readers":
        work = Path(sys.argv[2]).resolve()
        prepare(work, ["tail", "local", "reader"])
        for task in [bench, summary, jit]:
            task(work, READERS, "readers")
    elif len(sys.argv) == 3 and sys.argv[1] in ("bench", "jit", "summary"):
        {"bench": bench, "jit": jit, "summary": summary}[sys.argv[1]](Path(sys.argv[2]).resolve())
    else:
        sys.exit("hotspot.py prepare | bench|jit|summary|readers WORK")
