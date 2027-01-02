"""Run an existing suite on the experimental WasmEdge server with strict expectations."""
from argparse import ArgumentParser
from importlib.util import module_from_spec, spec_from_file_location
from pathlib import Path
import sys
import unittest

DEMO = Path(__file__).resolve().parents[5] / "wasi/tests/hosts"
sys.path.insert(0, str(DEMO))
from runtime_host import run_host


class WasmEdge:
    runtime = "wasmedge"
    raw_differences = {}

    def __init__(self, component):
        self.component = component

    def prepare(self):
        if not self.component.is_file():
            raise FileNotFoundError(self.component)

    def serve(self, directory=None, **variables):
        args = ["wasmedge", "serve", "--enable-component", "--addr", "127.0.0.1:0"]
        if directory:
            args.extend(["--dir", f"/contract:{directory}"])
        for key, value in variables.items():
            args.extend(["--env", f"{key}={value}"])
        return run_host([*args, "--", self.component], r"Serving HTTP on http://127\.0\.0\.1:(\d+)")


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("component", type=Path, help="path to server.wasm or tests.wasm")
    options, rest = parser.parse_known_args()
    directory = {"server.wasm": DEMO, "tests.wasm": DEMO.parent / "wasi-http-tests"}.get(options.component.name)
    if directory is None:
        parser.error("expected server.wasm or tests.wasm")
    spec = spec_from_file_location("fixture", directory / "test.py")
    suite = module_from_spec(spec)
    spec.loader.exec_module(suite)
    suite.host = WasmEdge(options.component.resolve())
    unittest.main(module=suite, argv=[sys.argv[0], *rest], verbosity=2)
