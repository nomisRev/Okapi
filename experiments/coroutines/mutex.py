"""Compare the eager client with the lazy tracker on the exchange worktree."""
from pathlib import Path
import shutil
import subprocess as sp
import sys
import tempfile

import inline
import typed

BASE = "dfb2b04"
COMPACT = "a30fbb3"
CLIENTS = ["eager", "lazy"]
CASES = {"steady": ["series", "steady"], "typed": ["allocations", "literal"],
         "paths": ["exchange", "paths"], "register": ["registrations"], "netty": ["bench", "calls"]}


def prepare(work):
    tree = work / "tree"
    tree.mkdir()
    with sp.Popen(["git", "archive", BASE], cwd=inline.ROOT, stdout=sp.PIPE) as archive:
        sp.run(["tar", "-x", "-C", tree], stdin=archive.stdout, check=True)
        assert archive.wait() == 0
    code = tree / "experiments/coroutines/src"
    shutil.copyfile(typed.HERE / "src/Registrations.kt", code / "Registrations.kt")
    main = code / "main.kt"
    main.write_text(inline.replace(main.read_text(), "    when (args.firstOrNull()) {", """    when (args.firstOrNull()) {
        "classpath" -> {
            println("JVM " + System.getProperty("java.home") + "/bin/java")
            println("CP " + System.getProperty("java.class.path"))
        }
        "registrations" -> registrations()"""))
    typed.build(work, "eager")
    source = tree / inline.CLIENT
    compact = sp.check_output(["git", "show", f"{COMPACT}:{inline.CLIENT}"], cwd=inline.ROOT)
    source.write_bytes(compact)
    sp.run(["git", "apply", "--unidiff-zero", "--directory", str(tree.relative_to(inline.ROOT)),
            str(typed.HERE / "mutex-first.patch")], cwd=inline.ROOT, check=True)
    typed.build(work, "lazy")
    source.write_bytes(compact)
    typed.build(work, "compact")
    for name in ("eager", "compact"):
        folder = work / "repeat" / name
        folder.mkdir(parents=True)
        shutil.copyfile(work / name / "compile.log", folder / "compile.log")


def bench(work, clients, cases=CASES):
    for i in range(6):
        for j, (case, args) in enumerate(cases.items()):
            if case == "netty" and i >= 2:
                continue
            print(i, case, flush=True)
            for name in clients if (i + j) % 2 == 0 else reversed(clients):
                folder = work / name
                with (folder / f"{case}-{i}.log").open("w") as out:
                    sp.run([*inline.launch(folder), "experiment.MainKt", *args], cwd=folder,
                           stdout=out, stderr=sp.STDOUT, check=True)


def longer(work, case):
    # Use one harness per case and the original client jars. Give each mode 63 warm-up rounds.
    file = "Allocations.kt" if case == "typed" else "Series.kt"
    src = work / "tree/experiments/coroutines/src" / file
    harness = "warm-" + case
    original = src.read_text()
    try:
        if case == "typed":
            longer = inline.replace(original, "if (tiny) 1 else 14", "if (tiny) 1 else 70")
            src.write_text(inline.replace(longer, "round >= 7 || tiny", "round >= 63 || tiny"))
        else:
            longer = inline.replace(original, "repeat(12) { round", "repeat(70) { round")
            src.write_text(inline.replace(longer, "round >= 5", "round >= 63"))
        typed.build(work, harness)
    finally:
        src.write_text(original)
    for name in ("eager", "compact"):
        folder = work / harness / name
        folder.mkdir(parents=True, exist_ok=True)
        cp = (work / name / "compile.log").read_text()
        jar = "coroutines-jvm.jar"
        (folder / "compile.log").write_text(inline.replace(cp, str(work / name / jar), str(work / harness / jar)))
    bench(work / harness, ["eager", "compact"], {case: CASES[case]})


def results(work):
    for campaign, folder, clients, cases in [
        ("initial", work, CLIENTS, CASES),
        ("compact", work / "repeat", ["eager", "compact"], CASES),
        ("long", work / "warm-typed", ["eager", "compact"], ["typed"]),
        ("long", work / "warm-steady", ["eager", "compact"], ["steady"]),
    ]:
        for row in samples(folder, clients, cases):
            yield [campaign, *row]


def samples(work, clients, cases):
    for case in cases:
        for i in range(2 if case == "netty" else 6):
            for name in clients:
                label = "plain"
                count = 0
                log = work / name / f"{case}-{i}.log"
                for line in log.read_text().splitlines():
                    fields = line.split()
                    if not fields or line.startswith("assertions="):
                        continue
                    if case == "paths" and fields[0] == "OTel":
                        label = "otel"
                    if case == "steady" and fields[0] == "steady":
                        _, trace, every, ns, cpu, size = fields
                        row = (trace + "-" + every, ns, cpu, size)
                    elif case == "typed" and fields[0] == "cost":
                        _, _, mode, ns, cpu, size = fields
                        row = (mode, ns, cpu, size)
                    elif case == "register" and fields[0] == "register":
                        _, mode, ns, size = fields
                        row = (mode, ns, "", size)
                    elif case == "paths" and fields[0] in ("memory", "memory-yield", "block", "read", "read-yield", "discard"):
                        row = (label + "-" + fields[0], fields[1], "", fields[2])
                    elif case == "netty" and fields[0] in ("netty", "netty-stream"):
                        row = (fields[0], fields[1], "", fields[2])
                    else:
                        continue
                    count += 1
                    yield [case, i, name, *row]
                assert count == {"steady": 6, "typed": 3, "register": 4, "paths": 12, "netty": 2}[case], log


def summary(work):
    from statistics import median
    groups = {}
    for campaign, case, i, name, mode, ns, cpu, size in results(work):
        groups.setdefault((campaign, case, mode, name), []).append([float(ns), float(cpu) if cpu else None, float(size)])
    print("campaign case mode client wall-ns cpu-ns bytes, median [min,max]")
    for key, values in groups.items():
        print(*key, *(f"{median(x):.1f} [{min(x):.1f},{max(x):.1f}]" if x[0] is not None else "-" for x in zip(*values)))


if __name__ == "__main__":
    if sys.argv[1:] == ["prepare"]:
        (inline.ROOT / "build").mkdir(exist_ok=True)
        work = Path(tempfile.mkdtemp(prefix="mutex-", dir=inline.ROOT / "build"))
        print(work, flush=True)
        prepare(work)
    elif len(sys.argv) == 3 and sys.argv[1] in ("bench", "summary", "profile", "csv"):
        work = Path(sys.argv[2]).resolve()
        if sys.argv[1] == "profile":
            for name in (*CLIENTS, "compact"):
                typed.trace(work, name)
                typed.profile(work, name)
        elif sys.argv[1] == "csv":
            import csv
            out = csv.writer(sys.stdout, lineterminator="\n")
            out.writerow(["campaign", "case", "pair", "client", "mode", "wall_ns", "cpu_ns", "bytes"])
            out.writerows(results(work))
        elif sys.argv[1] == "bench":
            bench(work, CLIENTS)
            bench(work / "repeat", ["eager", "compact"])
            longer(work, "typed")
            longer(work, "steady")
        else:
            summary(work)
    else:
        sys.exit("mutex.py prepare | bench|profile|summary|csv WORK")
