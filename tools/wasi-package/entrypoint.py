"""Generate the Kotlin export for the HTTP world in the application module."""
from argparse import ArgumentParser
from pathlib import Path

DEFAULT_HANDLER = "impl.app"


def generate(target_dir: Path, handler: str = DEFAULT_HANDLER) -> Path:
    parts = handler.split(".")
    if not all(part.isidentifier() and part.strip("_") for part in parts):
        raise ValueError(f"Expected a Kotlin handler property such as {DEFAULT_HANDLER}, got {handler!r}")
    # Quote each identifier independently, including package names like 'when'.
    name = ".".join(f"`{part}`" for part in parts)
    source = f"""// Generated from the application's WASI HTTP handler.
package wasi.http.generated

import bindings.IncomingHandler
import bindings.invokeHandle
import http.HttpHandler
import http.wasi.wasiHandler
import {name} as application

private fun adapt(handler: HttpHandler): IncomingHandler = wasiHandler(handler)
private fun adapt(handler: IncomingHandler): IncomingHandler = handler
private val incoming = adapt(application)

@OptIn(kotlin.wasm.ExperimentalWasmInterop::class)
@kotlin.wasm.WasmExport("wasi:http/incoming-handler@0.2.9#handle")
fun handle(request: Int, response: Int) = incoming.invokeHandle(request, response)
"""
    target_dir.mkdir(parents=True, exist_ok=True)
    output = target_dir / "WasiHttpEntry.kt"
    output.write_bytes(source.encode("utf-8"))
    return output


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("target_dir", type=Path)
    parser.add_argument("handler", nargs="?", default=DEFAULT_HANDLER)
    args = parser.parse_args()
    try:
        generate(args.target_dir, args.handler)
    except ValueError as error:
        parser.error(str(error))
