"""Compile the fixed write parts against the independent-error endpoint builder."""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
PROBES = HERE.parent
REPO = PROBES.parents[1]
BASE = "6479f894e9f6590ae05c849a022d8b374445ff83"


def stage(root, base=BASE):
    with tempfile.TemporaryFile() as archive:
        subprocess.run(["git", "archive", base], cwd=REPO, stdout=archive, check=True)
        archive.seek(0)
        subprocess.run(["tar", "-xf", "-"], cwd=root, stdin=archive, check=True)
    project = root / "project.yaml"
    modules = project.read_text()
    assert "  - arena\n" in modules
    project.write_text(modules.replace("  - arena\n", "  - arena\n  - comparison\n  - comparison-inputs\n", 1))

    # Only the tag representation and write evaluator are needed from the older comparison.
    # Its first experiment had already exposed the field internally. The clean base keeps it private.
    shared = PROBES / "conditions"
    patch = (shared / "shared.patch").read_text().split("--- a/comparison-inputs/", 1)[0]
    patch = patch.replace("internal val tags:", "private val tags:")
    subprocess.run(["git", "apply", "-"], input=patch, text=True, cwd=root, check=True)
    for folder in ["comparison-inputs/src", "comparison/src", "comparison/test", "comparison/test@jvm"]:
        (root / folder).mkdir(parents=True)
    shutil.copy2(PROBES / "inputs/module.yaml", root / "comparison-inputs")
    shutil.copy2(PROBES / "module.yaml", root / "comparison")
    shutil.copy2(PROBES / "products/Models.kt", root / "comparison-inputs/src")
    shutil.copy2(shared / "FixedInputs.kt", root / "comparison-inputs/src")
    shutil.copy2(shared / "FixedParts.kt", root / "comparison/src")
    shutil.copy2(shared / "TagPart.kt", root / "http/src")
    shutil.copy2(PROBES / "individual/UnmodifiedSince.kt", root / "http/src")
    for folder in ("contract", "schema", "netty"):
        for path in (HERE / folder).glob("*.kt"):
            target = "test@jvm" if folder == "netty" else "test" if path.name.endswith("Test.kt") else "src"
            shutil.copy2(path, root / "comparison" / target)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default=BASE, help="another committed revision to check, e.g. HEAD")
    parser.add_argument("--wasm", action="store_true", help="also run common tests in browser WasmJS")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="write-contract-") as directory:
        root = Path(directory)
        stage(root, args.base)
        for target in (["jvm", "wasmJs"] if args.wasm else ["jvm"]):
            subprocess.run(["./kotlin", "test", "-m", "comparison", "-p", target], cwd=root, check=True)


if __name__ == "__main__":
    main()
