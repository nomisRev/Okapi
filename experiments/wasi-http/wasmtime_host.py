"""Start the same Wasmtime release for local builds and prebuilt CI artifacts."""
from pathlib import Path
import re
import subprocess
import sys
from threading import Timer
import unittest

HERE = Path(__file__).resolve().parent
WORK = HERE.parents[1] / "build" / "wasi-http"
RUNTIME = WORK / ("wasmtime.exe" if sys.platform == "win32" else "wasmtime")

sys.path.insert(0, str(HERE.parents[1] / "tools/wasi-package"))
from releases import install_wasmtime


def run_tests():
    unittest.main(argv=[arg for arg in sys.argv if arg != "--prebuilt"])


def prepare(component):
    if "--prebuilt" in sys.argv:
        artifact = WORK / f"{component}.wasm"
        if not artifact.is_file() or not artifact.stat().st_size:
            raise FileNotFoundError(f"Missing or empty prebuilt WASI component: {artifact}")
        install_wasmtime(WORK)
    else:
        task = "packageWasiTests" if component == "tests" else "packageWasi"
        wrapper = HERE.parents[1] / ("kotlin.bat" if sys.platform == "win32" else "kotlin")
        subprocess.run([wrapper, "do", task], cwd=wrapper.parent, check=True)


def serving_port(server, timeout=60):
    # Windows selectors cannot wait on a subprocess pipe. Killing a stalled
    # host releases readline even if it wrote only part of its first line.
    expired = False

    def abort():
        nonlocal expired
        expired = True
        server.kill()

    deadline = Timer(timeout, abort)
    deadline.start()
    try:
        line = server.stdout.readline()
    finally:
        deadline.cancel()
        deadline.join()
    if expired:
        raise TimeoutError("Wasmtime did not start")
    match = re.search(r"Serving HTTP on http://127\.0\.0\.1:(\d+)", line)
    if not match:
        raise RuntimeError(line or "Wasmtime exited before serving HTTP")
    return int(match[1])
