"""Run the conditional guard and its control in a pinned scratch project."""
import csv
from itertools import permutations
from pathlib import Path
import shutil
import subprocess as sp
import sys
import tempfile

import guards
import inline
import resources
import typed

ROOT = inline.ROOT
HERE = typed.HERE
REV = "4474d2f"
ARMS = ("fused", "checked")


def prepare(work):
    tree = work / "tree"
    tree.mkdir()
    with sp.Popen(["git", "archive", REV], cwd=ROOT, stdout=sp.PIPE) as archive:
        sp.run(["tar", "-x", "-C", tree], stdin=archive.stdout, check=True)
        assert archive.wait() == 0
    module = tree / "experiments/coroutines"
    manifest = module / "module.yaml"
    manifest.write_text(inline.replace(manifest.read_text(), "  - ../../http-netty",
                                      "  - ../../http-netty\n  - ../../http-java\n  - ../../http-okhttp"))
    main = module / "src/main.kt"
    main.write_text(inline.replace(main.read_text(), '        "guards" -> guards()', '''        "guards" -> guards()
        "classpath" -> {
            println("JVM " + System.getProperty("java.home") + "/bin/java")
            println("CP " + System.getProperty("java.class.path"))
        }
        "sources" -> {
            sources(args)
            kotlin.system.exitProcess(0)
        }'''))
    build(work)


def build(work):
    tree = work / "tree"
    shutil.copyfile(HERE / "sources/Sources.kt", tree / "experiments/coroutines/src/Sources.kt")
    client = tree / inline.CLIENT
    fused = resources.client(REV)
    assert fused == resources.client(guards.FUSED)
    checked = guards.checked(fused)
    audit = inline.replace(checked, "    val guarded = Content.Stream(body.length,", '''    init {
      println("route " + (body.chunks is AbstractFlow<*>) + " " + body.chunks::class)
    }
    val guarded = Content.Stream(body.length,''')
    for name, src in [("audit", audit), ("fused", fused), ("checked", checked)]:
        client.write_text(src)
        typed.build(work, name)
        shutil.copyfile(client, work / name / "Client.kt")
        if name == "audit":
            resources.run(work, name, name, ["sources", name])


def slim(work):
    # A single AbstractFlow adapter instead of a flow builder and its captures.
    tree = work / "tree"
    client = tree / inline.CLIENT
    src = guards.checked(resources.client(REV))
    src = inline.replace(src, "import kotlinx.coroutines.flow.flow\n", "")
    src = inline.replace(src, "else flow { this@Opened.collect(this) }", """else object : AbstractFlow<ByteString>() {
        override suspend fun collectSafely(collector: FlowCollector<ByteString>) =
          this@Opened.collect(collector)
      }""")
    client.write_text(src)
    shutil.copyfile(HERE / "sources/Sources.kt", tree / "experiments/coroutines/src/Sources.kt")
    typed.build(work, "slim")
    shutil.copyfile(client, work / "slim/Client.kt")


def bench(work, group):
    for i in range(6):
        order = ARMS if i % 2 == 0 else ARMS[::-1]
        if group == "repeat":
            order = list(permutations((*ARMS, "slim")))[i]
        direction = "reverse" if i in (1, 2, 5) else "forward"
        for arm in order:
            print(group, i, arm, direction, flush=True)
            resources.run(work, arm, f"{group}-{i}", ["sources", "memory" if group == "repeat" else group, direction])


def verify(work, arms=(*ARMS, "slim")):
    tree = work / "tree"
    module = tree / "experiments/coroutines"
    for src in (HERE / "sources").glob("*Test.kt"):
        shutil.copyfile(src, module / "test" / src.name)
    # Expose just the benchmark's middleware to its tests in the scratch module.
    src = module / "src/Sources.kt"
    src.write_text(inline.replace((HERE / "sources/Sources.kt").read_text(),
                                  "private class StreamTraffic", "internal class StreamTraffic"))
    for arm in arms:
        shutil.copyfile(work / arm / "Client.kt", tree / inline.CLIENT)
        for debug in ("off", "on"):
            print("test", arm, debug, flush=True)
            log = work / arm / f"test-{debug}.log"
            with log.open("w") as out:
                sp.run(["./kotlin", "test", "-m", "coroutines", "-p", "jvm",
                        "--jvm-args=-Dkotlinx.coroutines.debug=" + debug],
                       cwd=tree, stdout=out, stderr=sp.STDOUT, check=True, timeout=300)
            print(log.read_text().splitlines()[-8:], flush=True)


def trace(work):
    tree = work / "tree"
    code = tree / "experiments/coroutines/src"
    main = code / "main.kt"
    before = main.read_text()
    shutil.copyfile(HERE / "sources/Restoration.kt", code / "Restoration.kt")
    try:
        main.write_text(inline.replace(before, '        "guards" -> guards()',
                                       '        "guards" -> guards()\n        "restoration" -> restoration()'))
        for arm in (*ARMS, "slim"):
            shutil.copyfile(work / arm / "Client.kt", tree / inline.CLIENT)
            for debug in ("off", "on"):
                print("restoration", arm, debug, flush=True)
                log = work / arm / f"trace-{debug}.log"
                with log.open("w") as out:
                    sp.run(["./kotlin", "run", "-m", "coroutines",
                            "--jvm-args=-Dkotlinx.coroutines.debug=" + debug, "--", "restoration"],
                           cwd=tree, stdout=out, stderr=sp.STDOUT, check=True, timeout=180)
                lines = [line for line in log.read_text().splitlines() if line.startswith("restore ")]
                assert len(lines) == 12, log
                print("\n".join(lines))
    finally:
        main.write_text(before)


def results(work):
    out = csv.writer(sys.stdout, lineterminator="\n")
    out.writerow(["case", "fork", "client", "mode", "wall_ns", "cpu_ns", "bytes", "chunks"])
    for group in ("memory", "net", "repeat"):
        for i in range(6):
            for arm in ((*ARMS, "slim") if group == "repeat" else ARMS):
                log = work / arm / f"{group}-{i}.log"
                lines = [line.split() for line in log.read_text().splitlines() if line.startswith("source ")]
                assert len(lines) == 9, log
                for _, engine, mode, wall, cpu, alloc, chunks in lines:
                    out.writerow([group if group == "repeat" else engine, i, arm, mode, wall,
                                  cpu if group != "net" else "", alloc, chunks])


if __name__ == "__main__":
    action = sys.argv[1]
    if action == "prepare":
        folder = Path(tempfile.mkdtemp(prefix="sources-", dir=ROOT / "build"))
        print(folder, flush=True)
        prepare(folder)
    else:
        folder = Path(sys.argv[2]).resolve()
        if action in ("memory", "net", "repeat"):
            bench(folder, action)
        else:
            {"build": build, "csv": results, "verify": verify, "slim": slim, "trace": trace}[action](folder)
