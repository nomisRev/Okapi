"""Export an editable project with a private copy of its published dependencies."""
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

from bundle import add_file
from package import ROOT
from publication import publish


def export(http: Path, plugin: Path, output: Path, crypto=None, addon=None):
    if (crypto is None) != (addon is None):
        raise ValueError("A crypto example needs both generated bindings and the matching add-on")
    with TemporaryDirectory(dir=output.parent) as temp:
        base = Path(temp)
        plain = ROOT / "experiments/wasi-http-consumer"
        fixture = ROOT / "experiments/wasi-crypto-consumer" if crypto else plain
        readme = "example-crypto.md" if crypto else "example.md"
        repository = publish(http, base, crypto)
        archive = base / output.name
        with ZipFile(archive, "w", ZIP_DEFLATED) as bundle:
            add_file(bundle, Path(__file__).with_name(readme), "README.md")
            add_file(bundle, Path(__file__).with_name("local_maven.py"), "package.py")
            add_file(bundle, plain / "project.yaml", "project.yaml")
            for name in ("app/module.yaml", "app/src/Main.kt"):
                add_file(bundle, fixture / name, name)
            if crypto:
                add_file(bundle, ROOT / "experiments/wasi-http/src/TrustedKey.kt", "app/src/TrustedKey.kt")
                add_file(bundle, ROOT / "experiments/wasi-http/tokens.mjs", "tokens.mjs")
                for script in ("settings.gradle.kts", "build.gradle.kts"):
                    add_file(bundle, ROOT / "experiments/wasi-gradle-consumer" / script, script)
            for name in ("kotlin", "kotlin.bat"):
                add_file(bundle, ROOT / name, name)
            for package in [plugin, addon] if addon else [plugin]:
                with ZipFile(package) as source:
                    for entry in source.infolist():
                        bundle.writestr(entry, source.read(entry))
            # The pinned versions need no timestamped Maven resolver state.
            for path in sorted((repository / "local/typedhttp").rglob("*")):
                if path.is_file() and path.name not in ("_remote.repositories", "maven-metadata-local.xml"):
                    add_file(bundle, path, "repository/" + path.relative_to(repository).as_posix())
        archive.replace(output)


def task_args(task, plain_name, crypto_name):
    _, name, output, *inputs = sys.argv
    expected = crypto_name if len(inputs) == 4 else plain_name
    if name != task or len(inputs) not in (2, 4) or Path(output) != ROOT / "build/wasi-http" / expected:
        sys.exit(f"Expected {task} task inputs and output {expected}")
    return Path(output), *map(Path, inputs)


if __name__ == "__main__":
    output, http, plugin, *optional = task_args("export", "wasi-example.zip", "wasi-example-crypto.zip")
    export(http, plugin, output, *optional)
    print(output)
