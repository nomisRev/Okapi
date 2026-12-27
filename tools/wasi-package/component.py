"""Build a Wasm core module and adapt it to the HTTP component world."""
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

from releases import install


def compile_app(project, module, build, wrapper):
    subprocess.run([wrapper, "build", "--project-dir", project,
                    "--build-dir", build, "-m", module], cwd=wrapper.parent, check=True)
    artifact = build / "artifacts/CompiledWebArtifact" / f"{module}wasmWasidebug"
    return artifact / "kotlin-output" / f"{module}.wasm"


def wrap(core, wit, project, work, plug=None):
    wasm = work / ("wasm-tools.exe" if os.name == "nt" else "wasm-tools")
    reactor = install(work, plug is not None)
    embedded = project / "embedded.wasm"
    http = project / "http.wasm"
    subprocess.run([wasm, "component", "embed", wit, core, "-o", embedded], check=True)
    subprocess.run([wasm, "component", "new", embedded, "--adapt",
                    f"wasi_snapshot_preview1={reactor}", "-o", http], check=True)
    result = plug(http, project, work) if plug else http
    subprocess.run([wasm, "validate", result], check=True)
    world = subprocess.check_output([wasm, "component", "wit", result], encoding="utf-8")
    if "export wasi:http/incoming-handler@0.2.9;" not in world or "import typed-http:crypto/" in world:
        sys.exit(f"Unexpected component interface for {core}")
    return result


if __name__ == "__main__":
    _, name, destination, crypto = sys.argv
    plugin = Path(__file__).resolve().parent
    project = plugin.parent
    wrapper = project / ("kotlin.bat" if os.name == "nt" else "kotlin")
    work = project / "build/wasi-http"
    output = Path(destination)
    if output.parent.resolve() != work or output.name != f"{name}.wasm":
        sys.exit("Expected a module output under build/wasi-http")
    if crypto not in ("true", "false"):
        sys.exit("Expected a boolean crypto setting")
    backend = project / "wasi-crypto/tools/crypto_backend.py"
    if crypto == "true" and not backend.is_file():
        sys.exit(f"Extract the matching WASI crypto add-on beside project.yaml. Missing {backend}")
    work.mkdir(parents=True, exist_ok=True)
    # The outer 'do' command holds its own build directory lock.
    core = compile_app(project, name, work / "toolchain", wrapper)
    if crypto == "true":
        subprocess.run([sys.executable, "-B", backend, core, output.resolve()], check=True)
    else:
        with TemporaryDirectory(dir=work) as temp:
            wrap(core, plugin / "wit", Path(temp), work).replace(output)
    print(output)
