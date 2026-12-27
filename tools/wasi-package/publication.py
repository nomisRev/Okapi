"""Publish the WASI modules to a disposable Maven repository for consumer tests."""
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from local_maven import environment
from metadata import artifact, validate
from package import HTTP_MODULES, KOTLIN, ROOT, stage


def require_missing_bindings(repository, command, diagnostic, **kwargs):
    # Keep every descriptor available, removing only the transitive leaf KLIB.
    klib = artifact(repository, "wasi-bindings-wasm-wasi", "klib")
    with TemporaryDirectory(dir=repository.parent) as temp:
        hidden = klib.rename(Path(temp) / klib.name)
        try:
            result = subprocess.run(command, capture_output=True, encoding="utf-8", **kwargs)
        finally:
            hidden.rename(klib)
    if result.returncode == 0:
        raise AssertionError(f"{command[0]} succeeded without {klib.name}")
    output = result.stdout + result.stderr
    if klib.name not in output or diagnostic not in output:
        raise AssertionError(f"Expected a resolution failure for {klib.name}, got:\n{output}")
    print(f"{command[0]} rejected the missing {klib.name}")


def publish(http: Path, base: Path):
    repository = base / "local repository"
    # The producer and its link outputs are gone before the consumer starts.
    with TemporaryDirectory(dir=base) as producer:
        stage(Path(producer), HTTP_MODULES, {"http": http / "bindings"}, publish=True)
        subprocess.run([KOTLIN, "publish", "mavenLocal", "-m", "http-wasi", "--transitive",
                        "--project-dir", producer], cwd=ROOT, env=environment(repository, ROOT), check=True)
    validate(repository)
    return repository
