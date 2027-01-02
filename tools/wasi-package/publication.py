"""Publish the WASI modules to a disposable Maven repository for consumer tests."""
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from local_maven import environment
from metadata import artifact, validate
from package import HTTP_MODULES, KOTLIN, ROOT, stage


def require_missing_bindings(repository, command, diagnostic, module="wasi-bindings", **kwargs):
    # Keep every descriptor available, removing only the transitive leaf KLIB.
    klib = artifact(repository, f"{module}-wasm-wasi", "klib")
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


def publish(http: Path, base: Path, crypto=None):
    repository = base / "local repository"
    # The producer and its link outputs are gone before the consumer starts.
    with TemporaryDirectory(dir=base) as producer:
        modules = HTTP_MODULES.copy()
        bindings = {"http": http / "bindings"}
        roots = ["-m", "http-wasi"]
        if crypto is not None:
            modules.extend(["kmp-jwt", "wasi/wasi-crypto", "wasi/cryptography-provider-wasi"])
            bindings["crypto"] = crypto / "bindings"
            roots.extend(["-m", "kmp-jwt", "-m", "wasi-crypto"])
        stage(Path(producer), modules, bindings, publish=True)
        subprocess.run([KOTLIN, "publish", "mavenLocal", *roots, "--transitive",
                        "--project-dir", producer], cwd=ROOT, env=environment(repository, ROOT), check=True)
    validate(repository, crypto=crypto is not None)
    return repository
