"""Export an editable project with a private copy of its published dependencies."""
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

from bundle import add_file
from package import ROOT
from publication import publish


def export(http: Path, plugin: Path, output: Path):
    with TemporaryDirectory(dir=output.parent) as temp:
        base = Path(temp)
        fixture = ROOT / "experiments/wasi-http-consumer"
        repository = publish(http, base)
        archive = base / output.name
        with ZipFile(archive, "w", ZIP_DEFLATED) as bundle:
            add_file(bundle, Path(__file__).with_name("example.md"), "README.md")
            add_file(bundle, Path(__file__).with_name("local_maven.py"), "package.py")
            for name in ("project.yaml", "app/module.yaml", "app/src/Main.kt"):
                add_file(bundle, fixture / name, name)
            for name in ("kotlin", "kotlin.bat"):
                add_file(bundle, ROOT / name, name)
            with ZipFile(plugin) as source:
                for entry in source.infolist():
                    bundle.writestr(entry, source.read(entry))
            # The pinned versions need no timestamped Maven resolver state.
            for path in sorted((repository / "local/typedhttp").rglob("*")):
                if path.is_file() and path.name not in ("_remote.repositories", "maven-metadata-local.xml"):
                    add_file(bundle, path, "repository/" + path.relative_to(repository).as_posix())
        archive.replace(output)


if __name__ == "__main__":
    _, name, output, http, plugin = sys.argv
    if name != "export" or Path(output) != ROOT / "build/wasi-http/wasi-example.zip":
        sys.exit("Expected the exportWasi task output")
    export(Path(http), Path(plugin), Path(output))
    print(output)
