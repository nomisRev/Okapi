"""Build isolated client variants at the cleanup commit and benchmark them on fresh JVMs."""
from pathlib import Path
import subprocess as sp
import sys
import tempfile

BASE = "3cba201"
HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
CLIENT = Path("http/src/Client.kt")
PROFILES = {
    "base": set(), "all": {"rest", "guard", "whole", "inline"},
    "inline": {"inline"}, "whole": {"whole"}, "rest": {"rest"}, "guard": {"guard"},
    "small": {"rest", "guard", "whole"},
    "send": {"inline", "send"}, "read": {"inline", "read"},
}


def replace(src, old, new):
    assert src.count(old) == 1, old
    return src.replace(old, new)


def variant(src, patched, changes):
    """Keep the original patch verbatim where possible. Separate its two edits to invoke."""
    if "rest" in changes:
        src = splice(src, patched, "  suspend fun rest()", "  fun giveUp()")
    if "guard" in changes:
        src = splice(src, patched, "  suspend fun handed(", "  suspend fun end()")
    if "inline" in changes:
        src = splice(src, patched, "  suspend fun <A> exchange(request:", "    val exchange = Exchange()")
        src = replace(src, "    exchange(request) { it.copy", "    runExchange({ it(request) }) { it.copy")
    if "whole" in changes:
        src = replace(src, "{ it.copy(body = it.body.whole(Long.MAX_VALUE)) }", """{ response ->
      if (response.body is Content.Stream) response.copy(body = response.body.whole(Long.MAX_VALUE)) else response
    }""")
    for side, other in [("send", "read"), ("read", "send")]:
        if side in changes:
            src = replace(src, f"crossinline {other}:", f"noinline {other}:")
    return src


def splice(src, patched, start, end):
    return src[:src.index(start)] + patched[patched.index(start):patched.index(end)] + src[src.index(end):]


def prepare(work, name, edit=None):
    tree = work / name
    tree.mkdir()
    with sp.Popen(["git", "archive", BASE], cwd=ROOT, stdout=sp.PIPE) as archive:
        sp.run(["tar", "-x", "-C", tree], stdin=archive.stdout, check=True)
        assert archive.wait() == 0
    source = tree / CLIENT
    base = source.read_text()
    sp.run(["git", "apply", "--unidiff-zero", "--directory", tree.relative_to(ROOT),
            HERE / "inline.patch"], cwd=ROOT, check=True)
    patched = source.read_text()
    assert variant(base, patched, PROFILES["all"]) == patched
    source.write_text(edit(base) if edit else variant(base, patched, PROFILES[name]))

    # Capture the actual Toolchain classpath once. Each measurement gets a new JVM.
    code = tree / "experiments/coroutines/src"
    main = code / "main.kt"
    main.write_text(replace(main.read_text(), "    when (args.firstOrNull()) {", """    when (args.firstOrNull()) {
        "classpath" -> {
            println("JVM " + System.getProperty("java.home") + "/bin/java")
            println("CP " + System.getProperty("java.class.path"))
        }
        "series" -> series(args[1])
        "handlers" -> handlers(args[1])
        "fixed", "changed" -> caller(args[0] == "changed")"""))
    for file in ("Series.kt", "Handlers.kt", "Caller.kt"):
        (code / file).write_text((HERE / "src" / file).read_text())
    with (tree / "compile.log").open("w") as log:
        sp.run(["./kotlin", "run", "-m", "coroutines", "--", "classpath"], cwd=tree,
               stdout=log, stderr=sp.STDOUT, check=True)
    launch(tree)


def launch(tree):
    lines = (tree / "compile.log").read_text().splitlines()
    java, = [s[4:] for s in lines if s.startswith("JVM ")]
    cp, = [s[3:] for s in lines if s.startswith("CP ")]
    return [java, "-ea", "-Dkotlinx.coroutines.debug=off", "-cp", cp]


def run(tree, case, log, flags=()):
    args = ["exchange", "paths"] if case == "original" else ["series", case]
    with log.open("w") as out:
        sp.run([*launch(tree), *flags, "experiment.MainKt", *args], cwd=tree,
               stdout=out, stderr=sp.STDOUT, check=True)


def bench(work, names):
    logs = work / "runs"
    logs.mkdir(exist_ok=True)
    for i in range(4):
        order = names if i < 2 else names[len(names)//2:] + names[:len(names)//2]
        for name in (order if i % 2 == 0 else reversed(order)):
            for case in ["original", "mixed", "isolated"]:
                print(i, name, case, flush=True)
                run(work / name, case, logs / f"{name}-{case}-{i}.log")


def jit(work, names):
    logs = work / "jit"
    logs.mkdir(exist_ok=True)
    for name in names:
        for case in ["mixed", "isolated"]:
            out = logs / f"{name}-{case}"
            run(work / name, case, out.with_suffix(".log"), [
                "-XX:+UnlockDiagnosticVMOptions", "-XX:+LogCompilation",
                "-XX:LogFile=" + str(out.with_suffix(".xml")),
            ])


def intervention(work, names):
    # Diagnostic only. Change one generated method in each fresh VM, never the global limits.
    logs = work / "override"
    logs.mkdir(exist_ok=True)
    for name in names:
        if name not in ("base", "inline", "all"):
            raise ValueError("override expects base, inline or all")
        method = ("http.HttpClient$exchange$result$1" if name == "base"
                  else "http.HttpClient$invoke$$inlined$runExchange$1")
        for i in range(4):
            for hint in (["default", "inline", "dontinline"] if i % 2 == 0
                         else ["dontinline", "inline", "default"]):
                flags = [] if hint == "default" else [f"-XX:CompileCommand={hint},{method}::invokeSuspend"]
                run(work / name, "mixed", logs / f"{name}-{hint}-{i}.log", flags)
        for hint in ["inline", "dontinline"]:
            log = logs / f"{name}-{hint}"
            run(work / name, "mixed", log.with_suffix(".log"), [
                f"-XX:CompileCommand={hint},{method}::invokeSuspend",
                "-XX:+UnlockDiagnosticVMOptions", "-XX:+LogCompilation",
                "-XX:LogFile=" + str(log.with_suffix(".xml")),
            ])


def scheduling(work, names):
    # Same first two measurements. Stop after the byte cases instead of timing streams.
    logs = work / "scheduling"
    logs.mkdir(exist_ok=True)
    for i in range(4):
        for name in (names if i % 2 == 0 else reversed(names)):
            for mode in (["normal", "batch"] if i < 2 else ["batch", "normal"]):
                flags = ["-Xbatch"] if mode == "batch" else []
                log = logs / f"{name}-{mode}-{i}.log"
                with log.open("w") as out:
                    sp.run([*launch(work / name), *flags, "experiment.MainKt", "exchange"],
                           cwd=work / name, stdout=out, stderr=sp.STDOUT, check=True)
                plain, _ = [s for s in log.read_text().splitlines() if s.startswith("memory-yield ")]
                print(name, i, mode, plain.split()[1:], flush=True)


def allocations(work, names):
    logs = work / "allocations"
    logs.mkdir(exist_ok=True)
    for name in names:
        for i in range(2):
            run(work / name, "mixed", logs / f"{name}-{i}.log", ["-XX:-EliminateAllocations"])


def batches(log, column=4):
    values = [float(s.split()[column]) for s in log.read_text().splitlines() if s.startswith("batch ")]
    assert len(values) == 8
    return values


def decisions(path):
    """Count recorded C2 decisions about the body passed to withContext for client(request)."""
    from collections import Counter
    from xml.etree import ElementTree
    root = ElementTree.parse(path)
    bodies = {"http.HttpClient$exchange$result$1", "http.HttpClient$invoke$$inlined$runExchange$1"}
    bodies.add("http.HttpClient$exchange$$inlined$runExchange$1")
    decisions = Counter()
    for task in root.iter("task"):
        if task.get("level", "4") != "4":
            continue
        nodes = {e.get("id"): e for e in task.iter() if e.tag in ("klass", "method")}
        for parse in task.iter("parse"):
            method = None
            for event in parse:
                if event.tag == "call":
                    method = nodes.get(event.get("method"))
                if event.tag not in ("inline_success", "inline_fail") or method is None:
                    continue
                owner = nodes.get(method.get("holder"))
                if owner is not None and owner.get("name") in bodies and method.get("name") == "invokeSuspend":
                    decisions[method.get("bytes"), event.tag, event.get("reason")] += 1
    print(path.stem, dict(decisions))


def summary(work, names):
    """Use a median per JVM so successive batches are not treated as independent forks."""
    from statistics import median
    print("variant sync first-yield bytes otel-yield otel-bytes mixed-first mixed-late isolated-first isolated-late")
    for name in names:
        rows = []
        for i in range(4):
            def lines(case):
                return (work / "runs" / f"{name}-{case}-{i}.log").read_text().splitlines()
            sync = [s.split() for s in lines("original") if s.startswith("memory ")]
            plain, trace = [s.split() for s in lines("original") if s.startswith("memory-yield ")]
            row = [int(sync[0][1]), int(plain[1]), int(plain[2]), int(trace[1]), int(trace[2])]
            for case in ["mixed", "isolated"]:
                times = batches(work / "runs" / f"{name}-{case}-{i}.log")
                row.extend([times[0], median(times[-3:])])
            rows.append(row)
        print(name, *(round(median(column), 1) for column in zip(*rows)))
    for name in names:
        for mode in ["normal", "batch"]:
            logs = sorted((work / "scheduling").glob(f"{name}-{mode}-?.log"))
            if len(logs) == 4:
                times = [int(next(line for line in log.read_text().splitlines()
                                  if line.startswith("memory-yield ")).split()[1]) for log in logs]
                print("scheduling", name, mode, median(times), times)
    for folder in ["jit", "override"]:
        for path in sorted((work / folder).glob("*.xml")):
            if path.stem.split("-")[0] in names:
                decisions(path)
    for folder, hints, column in [("override", ["default", "inline", "dontinline"], 4),
                                  ("allocations", [""], 5)]:
        for name in names:
            for hint in hints:
                prefix = "-".join(filter(None, (name, hint)))
                logs = sorted((work / folder).glob(f"{prefix}-[0-9].log"))
                if len(logs) == (4 if folder == 'override' else 2) and all(
                        'batch 8 ' in log.read_text() for log in logs):
                    late = [median(batches(log, column)[-3:]) for log in logs]
                    print(folder, prefix, round(median(late), 1), [round(t, 1) for t in late])


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("inline.py prepare [variants...] | bench|jit|override|allocations|scheduling|summary WORK [variants...]")
    selected = sys.argv[2:] if sys.argv[1] == "prepare" else sys.argv[3:]
    if set(selected) - PROFILES.keys():
        sys.exit("Known variants are " + ", ".join(PROFILES))
    if sys.argv[1] == "prepare":
        (ROOT / "build").mkdir(exist_ok=True)
        work = Path(tempfile.mkdtemp(prefix="inline-", dir=ROOT / "build"))
        print(work, flush=True)
        for name in selected or PROFILES:
            print(name, flush=True)
            prepare(work, name)
    else:
        action = {"allocations": allocations, "override": intervention, "bench": bench,
                  "jit": jit, "scheduling": scheduling, "summary": summary}[sys.argv[1]]
        default = ["base", "inline", "all"] if sys.argv[1] == "override" else list(PROFILES)
        action(Path(sys.argv[2]).resolve(), selected or default)
