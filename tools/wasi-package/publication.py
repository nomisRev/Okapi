"""Publish the WASI modules to a disposable Maven repository for consumer tests."""
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from package import HTTP_MODULES, KOTLIN, ROOT, stage


def environment(repository: Path, cwd: Path):
    # The wrapper splits options at spaces. Quote the full path in a JDK argument file.
    options = repository.parent / "publish.args"
    options.write_text(json.dumps(f"-Dmaven.repo.local={repository.as_posix()}", ensure_ascii=False),
                       encoding="utf-8")
    return {**os.environ, "KOTLIN_CLI_JAVA_OPTIONS": f"@{os.path.relpath(options, cwd)}"}


def publish(http: Path, base: Path):
    repository = base / "local repository"
    # The producer and its link outputs are gone before the consumer starts.
    with TemporaryDirectory(dir=base) as producer:
        stage(Path(producer), HTTP_MODULES, {"http": http / "bindings"}, publish=True)
        subprocess.run([KOTLIN, "publish", "mavenLocal", "-m", "http-wasi", "--transitive",
                        "--project-dir", producer], cwd=ROOT, env=environment(repository, ROOT), check=True)
    for module in HTTP_MODULES:
        name = f"{module}-wasm-wasi"
        artifact = repository / "local/typedhttp" / name / "0.0.1" / f"{name}-0.0.1.klib"
        if not artifact.is_file():
            raise FileNotFoundError(artifact)
    return repository
