"""Rebuild exchange prototypes in a scratch archive. See resources.md for usage."""
from pathlib import Path
import csv
import shutil
import subprocess as sp
import sys
import tempfile

import inline
import typed

BASE = "d507e24"
EAGER = "dfb2b04"
DRAIN = "f9dc7ac"


def client(rev):
    return sp.check_output(["git", "show", f"{rev}:{inline.CLIENT}"], cwd=inline.ROOT, text=True)


def prepare(work):
    tree = work / "tree"
    tree.mkdir()
    with sp.Popen(["git", "archive", BASE], cwd=inline.ROOT, stdout=sp.PIPE) as archive:
        sp.run(["tar", "-x", "-C", tree], stdin=archive.stdout, check=True)
        assert archive.wait() == 0
    code = tree / "experiments/coroutines/src"
    shutil.copyfile(typed.HERE / "src/Resources.kt", code / "Resources.kt")
    main = code / "main.kt"
    main.write_text(inline.replace(main.read_text(), "    when (args.firstOrNull()) {", """    when (args.firstOrNull()) {
        "classpath" -> {
            println("JVM " + System.getProperty("java.home") + "/bin/java")
            println("CP " + System.getProperty("java.class.path"))
        }
        "resources" -> resources(args.getOrNull(1))"""))
    typed.build(work, "lazy")
    for name, revision in [("eager", EAGER), ("linked", BASE), ("atomic", DRAIN), ("drain", DRAIN)]:
        (tree / inline.CLIENT).write_text(client(revision))
        if name in ("linked", "atomic"):
            patch = typed.HERE / f"resources-{name}.patch"
            sp.run(["git", "apply", "--unidiff-zero", "--directory", str(tree.relative_to(inline.ROOT)),
                    str(patch)], cwd=inline.ROOT, check=True)
        typed.build(work, name)


def run(work, name, label, args, flags=()):
    folder = work / name
    with (folder / f"{label}.log").open("w") as log:
        sp.run([*inline.launch(folder), *flags, "experiment.MainKt", *args], cwd=folder,
               stdout=log, stderr=sp.STDOUT, check=True)


def profile(work, name):
    for mode in ("upload", "stream", "both", "retry", "pending"):
        run(work, name, mode, ["resources", mode],
            ["-XX:-UseTLAB", "-XX:FlightRecorderOptions=stackdepth=64"])
        print(name, (work / name / f"{mode}.log").read_text().splitlines()[-1], flush=True)


def bench(work, names, count):
    for i in range(count):
        shift = i % len(names)
        order = names[shift:] + names[:shift]
        for name in order if i < len(names) else reversed(order):
            print(i, name, flush=True)
            run(work, name, f"resources-{i}", ["resources"])


def confirm(work):
    for i in range(6):
        for j, (label, args) in enumerate([
            ("check", ["resources"]),
            ("paths", ["exchange", "paths"]),
            ("typed", ["allocations", "literal"]),
            ("netty", ["bench", "calls"]),
        ]):
            if label == "netty" and i >= 2:
                continue
            print(i, label, flush=True)
            names = ["lazy", "drain"]
            if label == "check":
                names.append("atomic")
                names = names[i % 3:] + names[:i % 3]
            for name in (names if (i + j) % 2 == 0 else reversed(names)):
                run(work, name, f"{label}-{i}", args)


def fanout(work):
    # Keep the original measured library jars and use a single harness jar for both clients.
    src = work / "tree/experiments/coroutines/src"
    shutil.copyfile(typed.HERE / "src/Fanout.kt", src / "Fanout.kt")
    main = src / "main.kt"
    original = main.read_text()
    try:
        main.write_text(inline.replace(original, '        "resources" -> resources(args.getOrNull(1))',
                                       '        "resources" -> resources(args.getOrNull(1))\n        "fanout" -> fanout()'))
        typed.build(work, "fan")
    finally:
        main.write_text(original)
    for name in ("lazy", "drain"):
        folder = work / "fan" / name
        folder.mkdir(exist_ok=True)
        cp = (work / name / "compile.log").read_text()
        jar = "coroutines-jvm.jar"
        (folder / "compile.log").write_text(inline.replace(cp, str(work / name / jar), str(work / "fan" / jar)))
    for i in range(6):
        print(i, "fanout", flush=True)
        for name in (["lazy", "drain"] if i % 2 == 0 else ["drain", "lazy"]):
            run(work / "fan", name, f"fanout-{i}", ["fanout"])


def recheck(work):
    # Independent repetition of the path controls. The original run drifted between forks.
    for name in ("lazy", "drain"):
        folder = work / "repeat" / name
        folder.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(work / name / "compile.log", folder / "compile.log")
    for i in range(6):
        print(i, "recheck", flush=True)
        for name in (["lazy", "drain"] if i % 2 == 0 else ["drain", "lazy"]):
            run(work / "repeat", name, f"paths-{i}", ["exchange", "paths"])


def results(work):
    import mutex
    for case, names, count in [
        ("resources", ["lazy", "linked", "atomic", "eager"], 8),
        ("check", ["lazy", "drain", "atomic"], 6),
        ("fanout", ["lazy", "drain"], 6),
    ]:
        fan = case == "fanout"
        folder = work / "fan" if fan else work
        for i in range(count):
            for name in names:
                log = folder / name / f"{case}-{i}.log"
                lines = [line.split() for line in log.read_text().splitlines()
                         if line.startswith("fanout " if fan else "resources ")]
                assert len(lines) == (3 if fan else 8), log
                for _, mode, ns, *cpu, size in lines:
                    yield [case, i, name, mode, ns, cpu[0] if cpu else "", size]
    yield from mutex.samples(work, ["lazy", "drain"], ["paths", "typed", "netty"])
    for _, *row in mutex.samples(work / "repeat", ["lazy", "drain"], ["paths"]):
        yield ["recheck", *row]


def sites(work):
    from collections import Counter
    paths = [work / name / f"{mode}.jfr" for name in ("lazy", "drain")
             for mode in ("upload", "stream", "both", "pending", "retry")]
    java = inline.launch(work / "lazy")[0]
    output = sp.check_output([java, str(typed.HERE / "AllocationSites.java"), *paths], text=True)
    records = {}
    for line in output.splitlines():
        if line.endswith(".jfr"):
            table = Counter()
            records[Path(line)] = table
        else:
            amount, cls, frame = line.split()
            # Recording startup and stop frames belong to the outer benchmark, outside the calls.
            if "experiment.ResourcesKt$resources$1.invokeSuspend" in frame:
                continue
            if "$$Lambda" in cls:
                cls = cls.split("$$Lambda")[0] + "$$Lambda"
            table[cls, frame.split(":")[0]] += int(amount) / 512
    for path in paths[:5]:
        pair = [path, work / "drain" / path.name]
        for p in pair:
            measured = float(p.with_suffix(".log").read_text().split()[-1])
            assert abs(sum(records[p].values()) - measured) < 1, p
        a, b = [records[p] for p in pair]
        for key in sorted(a.keys() | b.keys()):
            if a[key] != b[key]:
                yield [path.stem, *key, a[key], b[key]]


if __name__ == "__main__":
    if sys.argv[1:] == ["prepare"]:
        (inline.ROOT / "build").mkdir(exist_ok=True)
        work = Path(tempfile.mkdtemp(prefix="resources-", dir=inline.ROOT / "build"))
        print(work, flush=True)
        prepare(work)
    elif len(sys.argv) == 3 and sys.argv[1] in ("profile", "bench", "csv", "sites", "recheck"):
        work = Path(sys.argv[2]).resolve()
        if sys.argv[1] == "profile":
            for name in ("lazy", "eager", "atomic", "drain"):
                profile(work, name)
        elif sys.argv[1] == "recheck":
            recheck(work)
        elif sys.argv[1] == "bench":
            bench(work, ["lazy", "linked", "atomic", "eager"], 8)
            confirm(work)
            fanout(work)
        else:
            out = csv.writer(sys.stdout, lineterminator="\n")
            if sys.argv[1] == "csv":
                out.writerow(["case", "fork", "client", "mode", "wall_ns", "cpu_ns", "bytes"])
                out.writerows(results(work))
            else:
                out.writerow(["mode", "class", "method", "lazy_bytes", "drain_bytes"])
                out.writerows(sites(work))
    else:
        sys.exit("resources.py prepare | profile|bench|recheck|csv|sites WORK")
