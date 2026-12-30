"""Layer the shared tag model and the alternatives onto the original comparison."""
from pathlib import Path
import runpy
import shutil
import subprocess

HERE = Path(__file__).resolve().parent


def install(root):
    root = Path(root)
    subprocess.run(["git", "apply", str(HERE / "shared.patch")], cwd=root, check=True)
    shutil.copy2(HERE / "TagPart.kt", root / "http/src/IfMatch.kt")
    for probe in ("individual", "aggregate"):
        runpy.run_path(str(HERE.parent / probe / "stage.py"))["install"](root)
    for folder, name in [
        ("comparison-inputs/src", "FixedInputs.kt"),
        ("comparison/src", "FixedParts.kt"),
        ("comparison/src", "FixedRoutes.kt"),
        ("comparison/test", "TagSemanticsTest.kt"),
        ("comparison/test", "ParityTest.kt"),
        ("comparison/test", "SpellingTest.kt"),
    ]:
        shutil.copy2(HERE / name, root / folder)


def check_required(root):
    """Run after the positive suites. Each call site should reject its missing tag."""
    probe = Path(root) / "comparison/src/RequiredProbe.kt"
    shutil.copy2(HERE / "RequiredProbe.kt.txt", probe)
    try:
        result = subprocess.run(["./kotlin", "build", "-m", "comparison", "-p", "jvm"],
                                cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    finally:
        probe.unlink()
    errors = result.stdout
    expected = ["individualMissing", "aggregateMissing", "fixedMissing"]
    if (result.returncode == 0 or errors.count("RequiredProbe.kt:") != 3
            or errors.count("Null cannot be a value of a non-null type 'EntityTags'") != 2
            or "'WriteConditions<EntityTags>' was expected" not in errors
            or not all(name in errors for name in expected)):
        raise RuntimeError(errors)
    print("Confirmed all three required write inputs reject null at compile time.")
