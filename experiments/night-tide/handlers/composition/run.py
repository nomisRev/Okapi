"""Extend the plain experiment in a temporary project. Never edit production sources."""
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
plain = runpy.run_path(str(here.parent / "plain/run.py"))
checker = runpy.run_path(str(here / "checker.py"))


def extend(root):
    src = root / "http/src"
    shutil.copy2(here / "More.kt", src / "Chain.kt")
    p = src / "EndpointBuilder.kt"
    p.write_text(p.read_text().replace("private val errors: Output<E>", "internal val errors: Output<E>"))
    # Keep the existing status-only builder overloads reified. Allow the
    # three-context interpreters to consume arbitrary Output payloads.
    p = src / "Choices.kt"
    s = p.read_text()
    prefix, rest = s.split('@JvmName("serverThree")', 1)
    p.write_text(prefix + '@JvmName("serverThree")' + rest.replace("X : Status, Y : Status, Z : Status", "X, Y, Z"))
    shutil.copy2(here / "Mixed.kt", root / "api/src")
    shutil.copy2(here / "MixedTest.kt", root / "night/test")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="night-tide-composition-") as work:
        root = Path(work)
        plain["prepare"](root)
        extend(root)
        subprocess.run(["./kotlin", "test", "-m", "night", "-p", "jvm"], cwd=root, check=True)
        checker["setup"](root)
        checker["verify"](root)
        plain["check_types"](root)
