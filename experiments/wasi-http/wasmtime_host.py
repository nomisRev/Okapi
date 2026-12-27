"""Start the same Wasmtime release for local builds and prebuilt CI artifacts."""
import sys

from runtime_host import WORK, run_host, wait_for_port
from releases import install_wasmtime

RUNTIME = WORK / ("wasmtime.exe" if sys.platform == "win32" else "wasmtime")
READY = r"Serving HTTP on http://127\.0\.0\.1:(\d+)"

# The HTTP parser strips fragments and rejects these inputs before the guest runs.
RAW_DIFFERENCES = {
    "a fragment": "[a] ? http://x.example",
    "a quote and braces": "refused 400",
    "an escaped host": "refused 400",
}


def prepare():
    install_wasmtime(WORK)


def serving_port(server, timeout=60):
    return wait_for_port(server, READY, timeout, server.kill)


def serve(component, directory=None, **variables):
    demo = component.name == "server.wasm"
    options = "cli"
    if demo:
        # Force writes to split at a host permit smaller than a flow chunk.
        options += ",http-outgoing-body-chunk-size=1024,http-outgoing-body-buffer-chunks=1"
    args = [RUNTIME, "serve", "--addr", "127.0.0.1:0", "-S", options, "-W", "gc,exceptions,function-references"]
    if directory:
        args.extend(["--dir", f"{directory}::/contract"])
    for key, value in variables.items():
        args.extend(["--env", f"{key}={value}"])
    return run_host([*args, component], READY, timeout=30 if demo else 60)
