"""Run from any directory with Python 3, patch, Node 22 and the project's Kotlin toolchain."""
from pathlib import Path
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
repo = here.parents[1]


def run(root, *args):
    subprocess.run(args, cwd=root, check=True)


with tempfile.TemporaryDirectory(prefix="typed-http-forms-") as directory:
    root = Path(directory)
    shutil.copy2(repo / "kotlin", root)
    for name in ("http", "http-ksp"):
        shutil.copytree(repo / name, root / name, ignore=shutil.ignore_patterns("build", ".kotlin"))
    run(root, "patch", "-p1", "-i", str(here / "parts.diff"))
    run(root, "patch", "-p1", "-i", str(here / "sections.diff"))
    run(root, "patch", "-p1", "-i", str(here / "cardinality.diff"))
    run(root, "patch", "-p1", "-i", str(here / "validation.diff"))
    for name in ("Form.kt", "Multipart.kt", "Decoder.kt", "Sections.kt", "Cardinality.kt", "Validation.kt", "StreamRules.kt"):
        shutil.copy2(here / name, root / "http/src")
    (root / "project.yaml").write_text("modules: [http, http-ksp, probe]\n")
    (root / "probe/src").mkdir(parents=True)
    shutil.copy2(here / "probe.yaml", root / "probe/module.yaml")
    shutil.copy2(here / "Main.kt", root / "probe/src")
    shutil.copy2(here / "Typed.kt", root / "probe/src")
    shutil.copy2(here / "Counts.kt", root / "probe/src")
    shutil.copy2(here / "Values.kt", root / "probe/src")
    run(root, "./kotlin", "build", "-m", "http")
    run(root, "node", str(here / "fixtures.mjs"), "write")
    run(root, "./kotlin", "run", "-m", "probe", "--", directory)
    run(root, "node", str(here / "fixtures.mjs"), "read")

    bad = here / "Misuse.kt"
    shutil.copy2(bad, root / "probe/src")
    result = subprocess.run(["./kotlin", "build", "-m", "probe", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    for number, line in enumerate(bad.read_text().splitlines(), 1):
        if line.startswith("val wrong") and (result.returncode == 0 or f"Misuse.kt:{number}:" not in result.stdout):
            raise SystemExit(result.stdout + f"\nExpected a compile error for {line}")
    print("Compiler refused invalid placements, cases and constraint combinations.")
