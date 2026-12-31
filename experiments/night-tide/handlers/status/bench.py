"""Run JMH on the two actual JVM builds. Requires a JDK on PATH."""
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile
import argparse

here = Path(__file__).resolve().parent
handlers = here.parent


def build(root, variant):
    runpy.run_path(str(handlers.parent / "run.py"))["prepare"](root)
    runpy.run_path(str(handlers / "run.py"))["configure"](root, variant)
    with (root / "project.yaml").open("a") as out:
        out.write("  - bench\n")
    (root / "bench/src").mkdir(parents=True)
    (root / "bench/module.yaml").write_text("""product: jvm/app
dependencies:
  - ../http-netty
  - org.openjdk.jmh:jmh-core:1.37
  - org.openjdk.jmh:jmh-generator-annprocess:1.37
settings:
  kotlin:
    version: 2.5.0
  jvm:
    mainClass: bench.BenchKt
""")
    shutil.copy2(here / "Bench.kt", root / "bench/src")


def compile_benchmark(root, variant):
    src = root / "bench/src/Bench.kt"
    source = (here / "Bench.kt").read_text()
    mapper = "HttpResponseStatus.valueOf(status.code)"
    if variant == "open":
        # Expose only in this throwaway benchmark module.
        netty = root / "http-netty/src/NettyStatus.kt"
        netty.write_text(netty.read_text().replace("internal fun Status.nettyStatus", "fun Status.nettyStatus"))
        source = source.replace("import http.*", "import http.*\nimport http.netty.nettyStatus")
        mapper = "status.nettyStatus()"
    src.write_text(source.replace("NETTY_MAPPING", mapper)
                   .replace("DECLARED_ERROR", "Status.NotFound" if variant == "open" else "Unit"))
    result = subprocess.run(["./kotlin", "run", "-m", "bench", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if result.returncode:
        raise SystemExit(result.stdout)
    cp = next(line.split("=", 1)[1] for line in result.stdout.splitlines() if line.startswith("BENCH_CP="))
    subprocess.run(["javac", "-cp", cp, "-processorpath", cp, "-d", "jmh",
                    str(here / "StatusBench.java")], cwd=root, check=True)
    (root / "bench-cp").write_text(cp)


def measure(root, result, forks=3, pattern="bench.StatusBench.*", batch=False):
    cp = (root / "bench-cp").read_text()
    subprocess.run(["java", "-cp", "jmh:" + cp, "org.openjdk.jmh.Main", pattern,
                    "-f", str(forks), "-wi", "4", "-i", "6", "-w", "350ms", "-r", "350ms",
                    "-jvmArgs", "-Xms256m -Xmx256m" + (" -Xbatch" if batch else ""), "-prof", "gc", "-foe", "true",
                    "-rf", "json", "-rff", str(result)], cwd=root, check=True)


def alternate(baseline, candidate, output):
    # Reverse the order on alternate pairs, and wait for JIT work at compilation points.
    for i in range(4):
        order = [("inline", baseline), ("cached", candidate)]
        for label, root in (order if i % 2 == 0 else reversed(order)):
            measure(root, output / f"pair-{i+1}-{label}.json", 1, "bench.StatusBench.mixed", batch=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    parser.add_argument("--mixed", action="store_true", help="Repeat the captured-path workload in five JVMs per variant")
    parser.add_argument("--alternate", action="store_true", help="Run four balanced pairs of the mixed workload with -Xbatch")
    args = parser.parse_args()
    output = args.out.resolve()
    output.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory() as work:
        for variant in ["roles", "open"]:
            root = Path(work) / variant
            root.mkdir()
            build(root, variant)
            compile_benchmark(root, variant)
        if args.alternate:
            alternate(Path(work)/"roles", Path(work)/"open", output)
            raise SystemExit(0)
        for variant in ["roles", "open"]:
            if args.mixed:
                measure(Path(work) / variant, output / (variant + "-mixed.json"), 5, "bench.StatusBench.mixed")
            else:
                measure(Path(work) / variant, output / (variant + ".json"))
