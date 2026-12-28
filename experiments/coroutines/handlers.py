"""Run one workload per JVM, pairing the two clients and reversing the order."""
from pathlib import Path
from statistics import median
import gzip
import shutil
import subprocess as sp
import sys
import tempfile

import hotspot
import inline

CLIENTS = ["base", "reader"]
CASES = ["original", "same", "client", "class", "yield", "both", "warm",
         "wire1", "wire2", "wire4", "chain1", "chain2", "chain4", "otel1", "otel4"]
CALLERS = ["fixed", "changed"]
FORKS = 6


def run(work, name, case, suffix, flags=()):
    tree = work / name
    args = ["exchange"] if case == "original" else ["handlers", case]
    if case in CALLERS:
        args = [case]
    log = work / f"{name}-{case}-{suffix}.log"
    with log.open("w") as out:
        sp.run([*inline.launch(tree), *flags, "experiment.MainKt", *args], cwd=tree,
               stdout=out, stderr=sp.STDOUT, check=True)


def bench(work, cases=CASES):
    for i in range(FORKS):
        start = i * 7 % len(cases)
        for case in cases[start:] + cases[:start]:
            print(i, case, flush=True)
            order = CLIENTS if (i + cases.index(case)) % 2 == 0 else reversed(CLIENTS)
            for name in order:
                run(work, name, case, i)


def rounds(log):
    data = {}
    for line in log.read_text().splitlines():
        if line.startswith("round "):
            _, index, *rest = line.split()
            data[int(index)] = list(map(float, rest))
    assert sorted(data) == list(range(-16, 24)), log
    return data


def sample(log):
    if any(f"-{case}-" in log.name for case in CALLERS):
        rows = [s.split() for s in log.read_text().splitlines() if s.startswith("batch ")]
        assert len(rows) == 5
        return [float(rows[0][4]), median(float(s[4]) for s in rows[2:]), float(rows[0][5])]
    if "-original-" in log.name:
        plain, otel = [s.split() for s in log.read_text().splitlines() if s.startswith("memory-yield ")]
        return [float(s) for s in plain[1:] + otel[1:]]
    rows = rounds(log)

    def cost(start, end, column=2):
        return median(rows[i][column] for i in range(start, end))

    return [cost(-7, 0), cost(0, 1), cost(1, 8), cost(17, 24),
            cost(0, 1, 3), cost(1, 8, 3), cost(17, 24, 3), cost(17, 24, 4)]


def summary(work):
    print("original: plain ns B / OTel ns B")
    print("handlers: before first early late / CPU first early late / B late")
    print("fixed/changed: first late ns / first B")
    for case in CASES + CALLERS:
        for name in CLIENTS:
            samples = [sample(work / f"{name}-{case}-{i}.log") for i in range(FORKS)]
            print(case, name, *(f"{median(x):.1f} [{min(x):.1f},{max(x):.1f}]" for x in zip(*samples)))


def export(work):
    import csv
    out = csv.writer(sys.stdout, lineterminator="\n")
    out.writerow(["case", "client", "pair", "before_ns", "first_50k_ns", "early_ns", "late_ns",
                  "first_50k_cpu_ns", "early_cpu_ns", "late_cpu_ns", "bytes_per_call"])
    for case in CASES + CALLERS:
        for i in range(FORKS):
            for name in CLIENTS:
                values = sample(work / f"{name}-{case}-{i}.log")
                if case == "original":
                    for label, ns, size in [(case, *values[:2]), ("original-otel", *values[2:])]:
                        out.writerow([label, name, i, "", "", ns, "", "", "", "", size])
                elif case in CALLERS:
                    early, late, size = values
                    out.writerow([case, name, i, "", "", early, late, "", "", "", size])
                else:
                    out.writerow([case, name, i, *values])


def jit(work, cases=CASES):
    for case in cases:
        for name in CLIENTS:
            print(name, case, flush=True)
            path = work / f"{name}-{case}-jit.xml"
            run(work, name, case, "jit", ["-XX:+UnlockDiagnosticVMOptions",
                                        "-XX:+LogCompilation", f"-XX:LogFile={path}"])
            with path.open("rb") as src, gzip.open(str(path) + ".gz", "wb", compresslevel=2) as dst:
                shutil.copyfileobj(src, dst)
            path.unlink()


def decisions(root):
    # C2 may inline the enclosing method into another compilation. Stay in the
    # specific parse and at the BCI of Function2.invoke in these Kotlin builds.
    sites = {"http.HttpClient$1": ("engine", "120"),
             "http.HttpClient$exchange$2": ("outer", "63"),
             "http.HttpClient$invoke$$inlined$runExchange$1": ("outer", "88")}
    for task in root.iter("task"):
        if task.get("level", "4") != "4":
            continue
        nodes = {e.get("id"): e for e in task.iter() if e.tag in ("klass", "method")}
        for parse in task.iter("parse"):
            method = nodes[parse.get("method")]
            owner = nodes[method.get("holder")].get("name")
            if owner not in sites or method.get("name") != "invokeSuspend":
                continue
            site, bci = sites[owner]
            here = False
            for event in parse:
                if event.tag == "bc":
                    here = event.get("bci") == bci
                elif here and event.tag == "call":
                    target = nodes[event.get("method")]
                    callee = nodes[target.get("holder")].get("name")
                elif here and event.tag in ("inline_success", "inline_fail"):
                    yield site, callee, event.get("reason")


def explain(path):
    from collections import Counter
    from xml.etree import ElementTree

    with gzip.open(path) as src:
        root = ElementTree.parse(src)
    log = path.with_suffix("").with_suffix(".log")
    lines = log.read_text().splitlines()
    # Report absolute VM uptime for the unchanged original, which has no timestamps.
    start = next((int(s.split()[2]) for s in lines if s.startswith(("round 0 ", "batch 0 "))), 0)
    print(log.stem, "origin ms", start)
    # Runtime traps have a thread and JVM stack. Parse-time traps are just possible exits.
    traps = {}
    for trap in root.iter("uncommon_trap"):
        if not trap.get("thread") or not len(trap):
            continue
        owner, method, *_ = trap[0].get("method").split()
        ms = round(1000 * float(trap.get("stamp"))) - start
        if ms >= -1 and owner.startswith(("http.HttpClient", "experiment.MainKt")):
            key = owner, method, trap[0].get("bci"), trap.get("reason")
            traps.setdefault(key, []).append(ms)
    for key, times in traps.items():
        print("  trap", *key, "ms", min(times), max(times), "count", len(times))
    for key, count in sorted(Counter(decisions(root)).items()):
        print("  C2", *key, count)
    for e in root.iter("nmethod"):
        if e.get("compiler") == "c2" and e.get("method", "").startswith("http.HttpClient"):
            ms = round(1000 * float(e.get("stamp"))) - start
            if ms >= 0:
                print("  installed", ms, *e.get("method").split()[:2])

if __name__ == "__main__":
    if sys.argv[1:] == ["prepare"]:
        (inline.ROOT / "build").mkdir(exist_ok=True)
        work = Path(tempfile.mkdtemp(prefix="handlers-", dir=inline.ROOT / "build"))
        print(work, flush=True)
        hotspot.prepare(work, CLIENTS)
    elif len(sys.argv) == 3 and sys.argv[1] == "callers":
        work = Path(sys.argv[2]).resolve()
        bench(work, CALLERS)
        jit(work, CALLERS)
    elif len(sys.argv) == 3 and sys.argv[1] == "explain":
        for path in sorted(Path(sys.argv[2]).glob("*-jit.xml.gz")):
            explain(path)
    elif len(sys.argv) == 3 and sys.argv[1] in ("bench", "summary", "jit", "csv"):
        {"bench": bench, "summary": summary, "jit": jit, "csv": export}[sys.argv[1]](Path(sys.argv[2]).resolve())
    else:
        sys.exit("handlers.py prepare | bench|callers|summary|csv|jit|explain WORK")
