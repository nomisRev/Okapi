"""Bundle a local Toolchain plugin and the exact WIT used for the HTTP KLIB."""
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

HERE = Path(__file__).resolve().parent


def add_file(archive: ZipFile, source: Path, name: str):
    # ZipInfo's default timestamp is the ZIP epoch. Do not copy checkout
    # mtimes or umask-dependent permissions into either distribution.
    entry = ZipInfo(name)
    entry.create_system = 3
    entry.external_attr = (0o100755 if name == "kotlin" else 0o100644) << 16
    archive.writestr(entry, source.read_bytes(), compress_type=ZIP_DEFLATED)


def bundle(http, output):
    with TemporaryDirectory(dir=output.parent) as temp:
        archive = Path(temp) / output.name
        with ZipFile(archive, "w", ZIP_DEFLATED) as plugin:
            for name in ("module.yaml", "plugin.yaml", "src/Component.kt"):
                add_file(plugin, HERE / "plugin" / name, f"wasi-component/{name}")
            for name in ("component.py", "entrypoint.py", "releases.py", "releases.sha256", "download.py"):
                add_file(plugin, HERE / name, f"wasi-component/{name}")
            add_file(plugin, http / "sample-LICENSE", "wasi-component/sample-LICENSE")
            add_file(plugin, http / "wit/world.wit", "wasi-component/wit/world.wit")
            dependencies = sorted((http / "wit/deps").rglob("*.wit"))
            if not dependencies:
                raise ValueError(f"No HTTP WIT dependencies in {http}")
            for path in dependencies:
                add_file(plugin, path, "wasi-component/" + path.relative_to(http).as_posix())
        archive.replace(output)
    print(output)


if __name__ == "__main__":
    _, name, output, http = sys.argv
    if name != "plugin" or Path(output) != HERE.parents[1] / "build/wasi-http/wasi-component.zip":
        sys.exit("Expected the packageWasiPlugin task output")
    bundle(Path(http), Path(output))
