"""Install the runnable comparison. Keep intentionally ambiguous source out of normal builds."""
from pathlib import Path
import shutil
import subprocess

HERE = Path(__file__).resolve().parent


def install(root):
    for source in ("Versioned.kt", "ReadExamples.kt"):
        shutil.copy2(HERE / source, root / "comparison/src")
    shutil.copy2(HERE / "VersionedTest.kt", root / "comparison/test")


def check_overload(root):
    """Run last in a disposable checkout. A positive compilation is a change to investigate."""
    for name in ("Overload", "OverloadClient"):
        shutil.copy2(HERE / f"{name}.kt.txt", root / f"comparison/src/{name}.kt")
    result = subprocess.run(["./kotlin", "build", "-m", "comparison", "-p", "jvm"],
                            cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if result.returncode == 0 or result.stdout.count("Overload resolution ambiguity between candidates") != 2:
        raise RuntimeError(result.stdout)
    for line in result.stdout.splitlines():
        if "Overload resolution ambiguity" in line or "Probe(products:" in line:
            print(line)
