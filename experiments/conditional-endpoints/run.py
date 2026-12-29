"""Exercise the API candidates against a pinned disposable copy of typed-http."""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
BASE = "177f35552ac7e4bc98ee125ed5449337a256488d"


def stage(root):
    with tempfile.TemporaryFile() as archive:
        subprocess.run(["git", "archive", BASE], cwd=REPO, stdout=archive, check=True)
        archive.seek(0)
        subprocess.run(["tar", "-xf", "-"], cwd=root, stdin=archive, check=True)

    def replace(name, old, new):
        path = root / name
        text = path.read_text()
        assert text.count(old) == 1, name
        path.write_text(text.replace(old, new))

    replace("project.yaml", "modules:\n  - arena", "modules:\n  - arena\n  - comparison\n  - comparison-inputs")
    # A transformed endpoint needs its original path and the composed input.
    replace("http/src/Endpoint.kt", "private class Described<", "internal class Described<")
    for path in (HERE / "overlay").glob("*.kt"):
        shutil.copy2(path, root / "http/src")
    shutil.copytree(HERE / "inputs", root / "comparison-inputs")
    shutil.copytree(HERE, root / "comparison", ignore=shutil.ignore_patterns("overlay", "inputs", "__pycache__"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--wasm", action="store_true", help="also run browser tests")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="conditional-") as directory:
        root = Path(directory)
        stage(root)
        for target in (["jvm", "wasmJs"] if args.wasm else ["jvm"]):
            subprocess.run(["./kotlin", "test", "-m", "comparison", "-p", target], cwd=root, check=True)


if __name__ == "__main__":
    main()
