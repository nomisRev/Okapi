"""Build isolated edits of the direct reader and measure them in fresh JVMs."""
from pathlib import Path
import os
import shutil
import subprocess as sp
import sys
import tempfile

import inline

BASE = "1ed45d2"
HERE = Path(__file__).resolve().parent
SRC = Path("http/src")


def prepare(work):
    tree = work / "tree"
    tree.mkdir()
    with sp.Popen(["git", "archive", BASE], cwd=inline.ROOT, stdout=sp.PIPE) as archive:
        sp.run(["tar", "-x", "-C", tree], stdin=archive.stdout, check=True)
        assert archive.wait() == 0
    code = tree / "experiments/coroutines/src"
    shutil.copyfile(HERE / "src/Allocations.kt", code / "Allocations.kt")
    main = code / "main.kt"
    main.write_text(inline.replace(main.read_text(), "    when (args.firstOrNull()) {", """    when (args.firstOrNull()) {
        "classpath" -> {
            println("JVM " + System.getProperty("java.home") + "/bin/java")
            println("CP " + System.getProperty("java.class.path"))
        }
        "allocations" -> allocations(args[1], args.getOrNull(2))"""))
    build(work, "base")


def build(work, name):
    tree = work / "tree"
    dest = work / name
    dest.mkdir(exist_ok=True)
    print("building", name, flush=True)
    with (tree / "compile.log").open("w") as log:
        sp.run(["./kotlin", "run", "-m", "coroutines", "--", "classpath"], cwd=tree,
               stdout=log, stderr=sp.STDOUT, check=True)
    java, *_, cp = inline.launch(tree)
    # Snapshot this build's project artifacts before incrementally building the next edit.
    entries = []
    for path in map(Path, cp.split(os.pathsep)):
        if tree in path.parents:
            path = Path(shutil.copyfile(path, dest / path.name))
        entries.append(str(path))
    (dest / "compile.log").write_text(f"JVM {java}\nCP " + os.pathsep.join(entries) + "\n")


def run(work, name, kind, suffix, flags=(), extra=()):
    tree = work / name
    args = ["series", "typed"] if kind == "original" else ["allocations", kind, *extra]
    log = tree / f"{kind}-{suffix}.log"
    with log.open("w") as out:
        sp.run([*inline.launch(tree), *flags, "experiment.MainKt", *args], cwd=tree,
               stdout=out, stderr=sp.STDOUT, check=True)
    return log


EDITS = {
    "accept": ("Endpoint.kt", [
        ("    /** Whether no part of the response", """    val defaults: Headers = accept?.let { Headers.of("Accept" to it) } ?: Headers.Empty

    /** Whether no part of the response"""),
        ("""    val accept = (this as Described).accept?.takeIf { "Accept" !in headers }
    return Request(method, path.render(message.captures), message.query.build(), if (accept == null) headers else headers + ("Accept" to accept), message.body)""",
         """    val defaults = (this as Described).defaults
    val sent = if (defaults.isEmpty() || "Accept" in headers) headers else headers + defaults
    return Request(method, path.render(message.captures), message.query.build(), sent, message.body)"""),
    ]),
    "path": ("Path.kt", [
        ("""    internal fun render(captured: Map<String, String>): List<String> =
        segments.map""", """    private val literal: List<String>? = if (names.isEmpty()) buildList {
        for (word in words) add(checkNotNull(word))
    } else null

    internal fun render(captured: Map<String, String>): List<String> =
        literal ?: segments.map"""),
    ]),
    "reader": ("Readings.kt", [
        (f"    return {{ {head}http.exchange(encode({arg})) {{ output.decode(it) }} }}",
         f"""    val read: suspend (Response) -> O = {{ output.decode(it) }}
    return {{ {head}http.exchange(encode({arg}), read) }}""")
        for head, arg in [("", "Unit"), ("input -> ", "input")]
    ]),
    "case": ("Output.kt", [
        ("    override fun decoder(status: Status): (suspend (Response) -> A)? = if (status != this.status) null else { response ->",
         """    override fun decoder(status: Status): (suspend (Response) -> A)? = if (status != this.status) null else read

    private val read: suspend (Response) -> A = { response ->"""),
    ]),
    "status": ("Output.kt", [
        ("""    internal suspend fun decode(response: Response): O {
        val decode = decoder(response.status)
        if (decode == null) {
            // Nobody reads the body of a status that was not declared, so the engine has its connection back here.
            response.body.discard()
            throw UnexpectedStatus(response.status)
        }
        return decode(response)
    }""", """    internal suspend fun decode(response: Response): O {
        val decode = decoder(response.status) ?: return unexpected(response)
        return decode(response)
    }

    private suspend fun unexpected(response: Response): O {
        // Nobody reads the body of a status that was not declared, so the engine has its connection back here.
        response.body.discard()
        throw UnexpectedStatus(response.status)
    }"""),
    ]),
    "empty": ("Endpoint.kt", [
        ("private class Described", """private val noInput = constant(Unit)

private class Described"""),
        ("literal(path), constant(Unit), output, Never", "literal(path), noInput, output, Never"),
        ("literal(path), constant(Unit), output, errors", "literal(path), noInput, output, errors"),
        ("    override fun encode(input: I): Request = request(this.input.written(input))",
         """    override fun encode(input: I): Request {
        if (this.input !== noInput) return request(this.input.written(input))
        val headers = if (accept == null) Headers.Empty else Headers.Empty + ("Accept" to accept)
        return Request(method, path.render(emptyMap()), headers = headers)
    }"""),
    ]),
}


def originals():
    return {f: sp.check_output(["git", "show", f"{BASE}:{SRC}/{f}"], cwd=inline.ROOT, text=True)
            for f, _ in EDITS.values()}


def variant(sources, edits):
    files = sources.copy()
    for edit in edits:
        file, changes = EDITS[edit]
        for old, new in changes:
            files[file] = inline.replace(files[file], old, new)
    return files


def combined(sources, name):
    # Precompute only endpoint invariants. Even the no-input overload makes a new request.
    empty = name != "general"
    edits = ["accept", "path", "reader"]
    if name != "lean":
        edits += ["status", "case"]
    files = variant(sources, edits + (["empty"] if empty else []))
    src = inline.replace(files["Endpoint.kt"], "    val accept: String? =", "    val defaults: Headers =")
    src = inline.replace(src, """
    val defaults: Headers = accept?.let { Headers.of("Accept" to it) } ?: Headers.Empty""",
                         """        ?.let { Headers.of("Accept" to it) } ?: Headers.Empty""")
    if empty:
        src = inline.replace(src, """        val headers = if (accept == null) Headers.Empty else Headers.Empty + ("Accept" to accept)
        return Request(method, path.render(emptyMap()), headers = headers)""",
                             """        return Request(method, path.render(emptyMap()), headers = defaults)""")
        src = inline.replace(src, "private val noInput = constant(Unit)\n\n", "")
        src = inline.replace(src, "// `Endpoint` is an interface", """// Only the two overloads with no input writer. A user-supplied Part<Unit, *> can still write a request.
private val noInput = constant(Unit)

// `Endpoint` is an interface""")
    files["Endpoint.kt"] = src
    return files


def variants(work, names):
    sources = originals()
    for name in names:
        files = combined(sources, name) if name in CHECK[1:] else variant(sources, [name])
        for file, text in files.items():
            dest = work / "tree" / SRC / file
            if dest.read_text() != text:
                dest.write_text(text)
        build(work, name)


KINDS = ["literal", "query", "path", "original"]
NAMES = ["base", *EDITS]
CHECK = ["base", "general", "combined", "lean"]
FORKS = 5


def bench(work, names=NAMES, prefix="run"):
    for i in range(FORKS):
        shift = i * (3 if len(names) == 7 else 1) % len(names)
        order = names[shift:] + names[:shift]
        for kind in KINDS:
            print(prefix, i, kind, flush=True)
            for name in order if i % 2 == 0 else reversed(order):
                run(work, name, kind, f"{prefix}-{i}")


def samples(work, names=NAMES, prefix="run"):
    for kind in KINDS:
        for name in names:
            for i in range(FORKS):
                lines = (work / name / f"{kind}-{prefix}-{i}.log").read_text().splitlines()
                costs = [s.split() for s in lines if s.startswith(("cost ", "steady "))]
                assert len(costs) == (6 if kind == "original" else 3)
                for tag, label, mode, wall, cpu, size in costs:
                    if tag == "steady":
                        mode = label + "-" + mode
                    yield [prefix, kind, name, i, mode, float(wall), float(cpu), float(size)]


def summary(rows):
    from statistics import median
    groups = {}
    for prefix, kind, name, i, mode, *costs in rows:
        groups.setdefault((prefix, kind, name, mode), []).append(costs)
    print("campaign endpoint build mode wall-ns cpu-ns bytes (median and range)")
    for key, values in groups.items():
        assert len(values) == FORKS
        print(*key, *(f"{median(x):.1f} [{min(x):.1f},{max(x):.1f}]" for x in zip(*values)))


def export(rows):
    import csv
    out = csv.writer(sys.stdout, lineterminator="\n")
    out.writerow(["campaign", "endpoint", "build", "fork", "mode", "wall_ns", "cpu_ns", "bytes"])
    out.writerows(rows)


def profile(work, name, force=False):
    mode = "forced" if force else "profile"
    flags = ["-XX:-UseTLAB", "-XX:FlightRecorderOptions=stackdepth=64"]
    if force:
        flags.append("-XX:CompileCommand=dontinline,http.PartKt::written")
    target = work / name / f"{mode}.jfr"
    log = run(work, name, "literal", mode, flags, [str(target)])
    print(name, *(s for s in log.read_text().splitlines() if s.startswith("recorded ")), flush=True)


def trace(work, name):
    agent = Path.home() / "Developer/coroutree/coroutree-agent/build/libs/coroutree-agent-0.1.0-SNAPSHOT.jar"
    target = work / name / "literal.ctrace"
    run(work, name, "literal", "trace",
        [f"-javaagent:{agent}=trace.file={target},include=http;experiment,live=false,pace=false,sessions.dir={work}/sessions"],
        ["trace"])


def sites(work):
    """Align the isolated object records and reconcile them with the caller-thread counters."""
    import csv
    from collections import Counter
    paths = [work / name / f"{mode}.jfr" for name in ("base", "lean") for mode in ("profile", "forced")]
    java = inline.launch(work / "base")[0]
    report = sp.check_output([java, str(HERE / "AllocationSites.java"), *paths], text=True)
    records = {}
    for line in report.splitlines():
        if line.endswith(".jfr"):
            table = Counter()
            records[Path(line)] = table
        else:
            amount, cls, site = line.split()
            if "$$Lambda" in cls:
                cls = cls.split("$$Lambda")[0] + "$$Lambda"
            table[cls, site.split(":")[0]] += int(amount)
    out = csv.writer(sys.stdout, lineterminator="\n")
    out.writerow(["class", "method", "base", "base_forced", "lean", "lean_forced"])
    counts = []
    for path in paths:
        lines = (path.parent / f"literal-{path.stem}.log").read_text().splitlines()
        marker, = [s for s in lines if s.startswith("recorded ")]
        _, count, expected = marker.split()
        counts.append(int(count))
        observed = sum(records[path].values()) / int(count)
        if observed != float(expected):
            print(f"{path}: {observed} B/call attributed, {expected} B/call measured", file=sys.stderr)
    for key in sorted(set().union(*records.values())):
        out.writerow([*key, *(records[p][key] / n for p, n in zip(paths, counts))])


def sampled(work):
    for mode in ("typed", "steady"):
        target = work / f"{mode}.jfr"
        inline.run(work / "base", mode, work / f"{mode}.log", [
            "-XX:FlightRecorderOptions=stackdepth=64",
            f"-XX:StartFlightRecording=settings=profile,jdk.ObjectAllocationSample#throttle=10000/s,filename={target}",
        ])


def results(work):
    yield from samples(work)
    yield from samples(work, CHECK, "check")


if __name__ == "__main__":
    if sys.argv[1:] == ["prepare"]:
        (inline.ROOT / "build").mkdir(exist_ok=True)
        work = Path(tempfile.mkdtemp(prefix="typed-", dir=inline.ROOT / "build"))
        print(work, flush=True)
        prepare(work)
        variants(work, EDITS)
    elif len(sys.argv) == 3:
        task = sys.argv[1]
        work = Path(sys.argv[2]).resolve()
        if task == "bench":
            bench(work)
        elif task == "check":
            variants(work, CHECK[1:])
            bench(work, CHECK, "check")
        elif task == "profile":
            sampled(work)
            profile(work, "base")
            profile(work, "base", force=True)
            profile(work, "lean")
            profile(work, "lean", force=True)
        elif task == "sites":
            sites(work)
        elif task == "trace":
            for name in ("base", "lean"):
                trace(work, name)
        elif task in ("summary", "csv"):
            (summary if task == "summary" else export)(results(work))
        else:
            sys.exit(f"Unknown command {task}")
    else:
        sys.exit("typed.py prepare | bench|check|profile|sites|trace|summary|csv WORK")
