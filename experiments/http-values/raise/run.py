"""Use the fluent experiment's scratch build with a two-context Raise client."""
from pathlib import Path
import runpy
import tempfile

here = Path(__file__).resolve().parent
fluent = runpy.run_path(str(here.parent / "fluent/run.py"))

if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        fluent["check"](Path(directory), here, (
            "generated clients", "property names", "a reusable path", "a built path",
            "zero and nine", "duplicate names", "a missing capture", "access and operation",
            "OpenAPI inherits", "an ambiguous response", "a local malformed response", "a shared request",
            "one application", "a workflow", "separate contexts", "ordinary groups", "identical payload",
        ))
