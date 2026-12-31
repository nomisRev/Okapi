"""Combine the production @Cases processor with the experimental fluent client."""
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
values = here.parent
repo = values.parents[1]
fluent = runpy.run_path(str(values / "fluent/run.py"))


def project(root, variant):
    fluent["project"](root, values / "raise")
    shutil.copy2(repo / "http-ksp/src/PartsProcessor.kt", root / "http-ksp/src")
    service = root / "http-ksp/resources/META-INF/services/com.google.devtools.ksp.processing.SymbolProcessorProvider"
    service.write_text("http.ksp.ClientProvider\nhttp.ksp.PartsProvider\n")
    subprocess.run(["patch", "-p1", "-s", "-i", str(variant / "outputs.patch")], cwd=root, check=True)
    shutil.copy2(variant / "Outputs.kt", root / "http/src")
    # KSP writes into platform sources. Consume those declarations from the next module.
    modules = root / "project.yaml"
    modules.write_text(modules.read_text().replace("  - http\n", "  - failures\n  - http\n"))
    (root / "failures/src").mkdir(parents=True)
    api = root / "api/module.yaml"
    shutil.copy2(api, root / "failures")
    api.write_text(api.read_text().replace("../http: exported", "../failures: exported"))
    for directory in ("failures/src", "http/test"):
        shutil.copy2(variant / "Failures.kt", root / directory)
    shutil.copy2(variant / "Orders.kt", root / "api/src")
    shutil.copy2(variant / "OutputTest.kt", root / "consumer/test")


def reject_overlap(root):
    shutil.copy2(here / "Ambiguous.kt", root / "failures/src")
    result = subprocess.run(["./kotlin", "build", "-m", "failures", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if not result.returncode or "@Cases has overlapping branches" not in result.stdout:
        raise SystemExit(result.stdout + "\nExpected an ambiguous encoder diagnostic")
    print("KSP rejected the ambiguous encoder", flush=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        fluent["check"](Path(directory), here, (
            "generated clients", "property names", "a reusable path", "a built path",
            "zero and nine", "duplicate names", "a missing capture", "access and operation",
            "OpenAPI inherits", "an ambiguous response", "a local malformed response", "a shared request",
            "one application", "a workflow", "separate contexts", "ordinary groups", "identical payload",
            "shared cases", "two siblings", "OpenAPI stays narrow", "one malformed", "overlapping cases",
            "independent module", "handwritten dispatch",
        ), prepare=project)
        reject_overlap(Path(directory))
