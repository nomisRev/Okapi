"""Bundle a local Toolchain plugin and the exact WIT used for the HTTP KLIB."""
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZIP_DEFLATED

HERE = Path(__file__).resolve().parent


def bundle(http, output):
    with TemporaryDirectory(dir=output.parent) as temp:
        archive = Path(temp) / output.name
        with ZipFile(archive, "w", ZIP_DEFLATED) as plugin:
            for name in ("module.yaml", "plugin.yaml", "src/Component.kt"):
                plugin.write(HERE / "plugin" / name, f"wasi-component/{name}")
            for name in ("component.py", "releases.py", "releases.sha256", "download.py"):
                plugin.write(HERE / name, f"wasi-component/{name}")
            plugin.write(http / "sample-LICENSE", "wasi-component/sample-LICENSE")
            plugin.write(http / "wit/world.wit", "wasi-component/wit/world.wit")
            dependencies = sorted((http / "wit/deps").rglob("*.wit"))
            if not dependencies:
                raise ValueError(f"No HTTP WIT dependencies in {http}")
            for path in dependencies:
                plugin.write(path, "wasi-component/" + path.relative_to(http).as_posix())
        archive.replace(output)
    print(output)


if __name__ == "__main__":
    _, name, output, http = sys.argv
    if name != "plugin" or Path(output) != HERE.parents[1] / "build/wasi-http/wasi-component.zip":
        sys.exit("Expected the packageWasiPlugin task output")
    bundle(Path(http), Path(output))
