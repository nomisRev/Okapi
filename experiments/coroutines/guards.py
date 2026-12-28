"""Isolate guard costs in a scratch archive. Raw and borrowed are deliberately unsafe controls."""
import csv
import os
from pathlib import Path
import shutil
import subprocess as sp
import sys
import tempfile

import inline
import resources
import typed

BASE = "c858b71"
FUSED = "f3c51c4"
NAMES = ["base", "forward", "fused", "relay", "raw", "borrowed"]


def splice(text, first, after, replacement):
    i = text.index(first)
    return text[:i] + replacement + text[text.index(after, i):]


def variant(src, name):
    if name == "base":
        return src
    if name == "forward":
        return inline.replace(src, "body.chunks.collect { emit(it) }", "body.chunks.collect(this@flow)")
    if name in ("fused", "relay", "raw", "borrowed"):
        src = resources.client(FUSED)
        if name == "relay":
            return inline.replace(src, "body.chunks.collect(collector)", "body.chunks.collect { collector.emit(it) }")
        if name == "raw":
            return src.replace("AbstractFlow", "Flow").replace("Flow<ByteString>()", "Flow<ByteString>").replace("fun collectSafely(", "fun collect(")
        if name == "borrowed":
            return splice(src, "        coroutineScope {", "      } catch (e: CancellationException)", """        if (!register(Started(this, currentCoroutineContext().job))) throw StreamOver(OVER)
        body.chunks.collect(collector)
""")
        return src
    raise ValueError(name)


def prepare(work):
    tree = work / "tree"
    tree.mkdir()
    with sp.Popen(["git", "archive", BASE], cwd=inline.ROOT, stdout=sp.PIPE) as archive:
        sp.run(["tar", "-x", "-C", tree], stdin=archive.stdout, check=True)
        assert archive.wait() == 0
    code = tree / "experiments/coroutines/src"
    shutil.copyfile(typed.HERE / "src/Guards.kt", code / "Guards.kt")
    main = code / "main.kt"
    main.write_text(inline.replace(main.read_text(), "    when (args.firstOrNull()) {", """    when (args.firstOrNull()) {
        "classpath" -> {
            println("JVM " + System.getProperty("java.home") + "/bin/java")
            println("CP " + System.getProperty("java.class.path"))
        }
        "guards" -> guards()"""))
    for name in NAMES:
        (tree / inline.CLIENT).write_text(variant(resources.client(BASE), name))
        typed.build(work, name)


def profile(work):
    for name in NAMES:
        resources.run(work, name, "stream", ["resources", "stream"],
                      ["-XX:-UseTLAB", "-XX:FlightRecorderOptions=stackdepth=64"])
        print(name, (work / name / "stream.log").read_text().splitlines()[-1], flush=True)


def bench(work):
    for i in range(6):
        order = NAMES[i:] + NAMES[:i]
        for name in order:
            print(i, name, flush=True)
            resources.run(work, name, f"guard-{i}", ["guards"])


def confirm(work):
    for i in range(6):
        for j, (case, args) in enumerate([("paths", ["exchange", "paths"]), ("resources", ["resources"])]):
            print(i, case, flush=True)
            for name in (["base", "fused"] if (i + j) % 2 == 0 else ["fused", "base"]):
                resources.run(work, name, f"{case}-{i}", args)


def trace(work, name):
    agent = Path.home() / "Developer/coroutree/coroutree-agent/build/libs/coroutree-agent-0.1.0-SNAPSHOT.jar"
    target = work / name / "stream.ctrace"
    resources.run(work, name, "trace", ["trace", "memory-stream", "6"],
                  [f"-javaagent:{agent}=trace.file={target},include=http;experiment,live=false,pace=false,sessions.dir={work}/sessions"])


def controls(work):
    tree = work / "tree"
    path = Path("experiments/coroutines/test/GuardTest.kt")
    shutil.copyfile(inline.ROOT / path, tree / path)
    for name in ("borrowed", "raw"):
        (tree / inline.CLIENT).write_text(variant(resources.client(BASE), name))
        result = sp.run(["tack", "test", "coroutines", "GuardTest", "-p", "jvm"], cwd=tree,
                        stdout=sp.PIPE, stderr=sp.STDOUT, text=True, timeout=220,
                        env=dict(os.environ, JAVA_TOOL_OPTIONS="-Dkotlinx.coroutines.debug=off"))
        (work / name / "controls.log").write_text(result.stdout)
        print(name, result.stdout, flush=True)
        expected = {"borrowed": "2 failed, 7 passed", "raw": "3 failed, 6 passed"}
        assert result.returncode != 0 and expected[name] in result.stdout, name


def checked(src):
    # Experimental only. Forward directly when the *source* installs a SafeCollector.
    raw = variant(src, "raw")
    raw = inline.replace(raw, "import kotlinx.coroutines.flow.Flow\n", """import kotlinx.coroutines.flow.AbstractFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
""")
    return inline.replace(raw, "    val guarded = Content.Stream(body.length, this)", """    val guarded = Content.Stream(body.length,
      if (body.chunks is AbstractFlow<*>) this else flow { this@Opened.collect(this) }
    )""")


def check_source(work):
    tree = work / "tree"
    (tree / inline.CLIENT).write_text(checked(resources.client(BASE)))
    src = Path("experiments/coroutines/test/GuardTest.kt")
    shutil.copyfile(inline.ROOT / src, tree / src)
    typed.build(work, "checked")
    resources.run(work, "checked", "stream", ["resources", "stream"],
                  ["-XX:-UseTLAB", "-XX:FlightRecorderOptions=stackdepth=64"])
    sp.run(["tack", "test", "coroutines", "GuardTest", "-p", "jvm"], cwd=tree, check=True,
           env=dict(os.environ, JAVA_TOOL_OPTIONS="-Dkotlinx.coroutines.debug=off"))


def compare_source(work):
    for i in range(4):
        for name in (["fused", "checked"] if i % 2 == 0 else ["checked", "fused"]):
            print(i, name, flush=True)
            resources.run(work, name, f"source-{i}", ["guards"])


def repeat(work):
    # All six orderings balance each of the three positions twice.
    from itertools import permutations
    for i, order in enumerate(permutations(("base", "fused", "checked"))):
        for name in order:
            print(i, name, flush=True)
            resources.run(work, name, f"repeat-{i}", ["guards"])


def results(work):
    import mutex
    for case, clients, count in [
        ("guard", NAMES, 6),
        ("resources", ["base", "fused"], 8),
        ("source", ["fused", "checked"], 6),
        ("repeat", ["base", "fused", "checked"], 6),
    ]:
        for i in range(4 if case == "source" else 6):
            for name in clients:
                path = work / name / f"{case}-{i}.log"
                lines = [line.split() for line in path.read_text().splitlines() if line.startswith("resources " if case == "resources" else "guard ")]
                assert len(lines) == count, path
                for _, mode, ns, cpu, size in lines:
                    yield [case, i, name, mode, ns, cpu, size]
    yield from mutex.samples(work, ["base", "fused"], ["paths"])


def sites(work):
    from collections import Counter
    paths = [work / name / "stream.jfr" for name in [*NAMES, "checked"]]
    java = inline.launch(work / "base")[0]
    output = sp.check_output([java, str(typed.HERE / "AllocationSites.java"), *paths], text=True)
    records = {}
    for line in output.splitlines():
        if line.endswith(".jfr"):
            table = Counter()
            records[Path(line)] = table
        else:
            amount, cls, frame = line.split()
            if "experiment.ResourcesKt$resources$1.invokeSuspend" in frame:
                continue
            if "$$Lambda" in cls:
                cls = cls.split("$$Lambda")[0] + "$$Lambda"
            table[cls, frame.split(":")[0]] += int(amount) / 512
    for path in paths:
        measured = float(path.with_suffix(".log").read_text().split()[-1])
        assert abs(sum(records[path].values()) - measured) < 1, path
    for key in sorted(set().union(*records.values())):
        yield [*key, *(records[p][key] for p in paths)]


def export(work, kind):
    out = csv.writer(sys.stdout, lineterminator="\n")
    if kind == "csv":
        out.writerow(["case", "fork", "client", "mode", "wall_ns", "cpu_ns", "bytes"])
        out.writerows(results(work))
    else:
        out.writerow(["class", "method", *NAMES, "checked"])
        out.writerows(sites(work))


if __name__ == "__main__":
    if sys.argv[1:] == ["prepare"]:
        (inline.ROOT / "build").mkdir(exist_ok=True)
        work = Path(tempfile.mkdtemp(prefix="guards-", dir=inline.ROOT / "build"))
        print(work, flush=True)
        prepare(work)
    elif len(sys.argv) == 3 and sys.argv[1] in ("profile", "bench", "trace", "controls", "source", "repeat", "csv", "sites"):
        work = Path(sys.argv[2]).resolve()
        cmd = sys.argv[1]
        if cmd == "profile":
            profile(work)
        elif cmd == "trace":
            for name in ("base", "fused"):
                trace(work, name)
        elif cmd == "repeat":
            repeat(work)
        elif cmd == "source":
            check_source(work)
            compare_source(work)
        elif cmd == "controls":
            controls(work)
        elif cmd == "bench":
            bench(work)
            confirm(work)
        else:
            export(work, cmd)
    else:
        sys.exit("guards.py prepare | profile|bench|trace|source|repeat|controls|csv|sites WORK")
