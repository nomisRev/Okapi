"""Add an independent feature downstream of the existing orders API."""
from pathlib import Path
import runpy
import shutil
import tempfile

here = Path(__file__).resolve().parent
values = here.parent
outputs = runpy.run_path(str(values / "outputs/run.py"))
fluent = outputs["fluent"]


def project(root, variant):
    outputs["project"](root, values / "outputs")
    modules = root / "project.yaml"
    modules.write_text(modules.read_text() + "  - renewals\n")
    (root / "renewals/src").mkdir(parents=True)
    descriptor = (root / "api/module.yaml").read_text().replace("../failures: exported", "../api: exported")
    (root / "renewals/module.yaml").write_text(descriptor)
    consumer = root / "consumer/module.yaml"
    consumer.write_text(consumer.read_text().replace("../api\n", "../renewals\n"))
    shutil.copy2(variant / "Split.kt", root / "http/src")
    shutil.copy2(variant / "Planned.kt", root / "api/src")
    shutil.copy2(variant / "Renewals.kt", root / "renewals/src")
    shutil.copy2(variant / "RenewalsTest.kt", root / "consumer/test")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        fluent["check"](Path(directory), here, (
            "generated clients", "property names", "a reusable path", "a built path",
            "zero and nine", "duplicate names", "a missing capture", "access and operation",
            "OpenAPI inherits", "an ambiguous response", "a local malformed response", "a shared request",
            "one application", "a workflow", "separate contexts", "ordinary groups", "identical payload",
            "shared cases", "two siblings", "OpenAPI stays narrow", "one malformed", "overlapping cases",
            "independent module", "handwritten dispatch",
            "split failures", "one local", "planned extension", "all representations", "lookup then renewal",
            "explicit result type", "same status", "two independent operations", "a generated constructor",
        ), prepare=project)
