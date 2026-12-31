"""Exercise local recovery on the generated clients from the extensions experiment."""
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
values = here.parent
repo = values.parents[1]
extensions = runpy.run_path(str(values / "extensions/run.py"))
fluent = extensions["fluent"]


def project(root, variant):
    extensions["project"](root, values / "extensions")
    shutil.copy2(variant / "Attempt.kt", root / "http/src")
    shutil.copy2(variant / "InferenceTest.kt", root / "consumer/test")
    setup_checker(root)


def setup_checker(root):
    checker = root / "http-checker"
    for folder in ("src", "resources"):
        shutil.copytree(repo / "http-checker" / folder, checker / folder)
    shutil.copy2(repo / "http-checker/module.yaml", checker)
    modules = root / "project.yaml"
    modules.write_text(modules.read_text().replace("  - http-ksp", "  - http-checker\n  - http-ksp"))
    entry = checker / "src/Plugin.kt"
    entry.write_text(entry.read_text().replace("+::StreamChecks", "+::StreamChecks\n        +::RaiseChecks")
                     .replace("ResponseErrors, StreamErrors)", "ResponseErrors, StreamErrors, RaiseWarnings)"))
    shutil.copy2(here / "RaiseChecks.kt", checker / "src")
    modules.write_text(modules.read_text().replace("  - renewals", "  - probe\n  - renewals"))
    (root / "probe/src").mkdir(parents=True)
    shutil.copy2(here / "Probe.kt", root / "probe/src")
    (root / "probe/module.yaml").write_text("""product: jvm/lib
dependencies:
  - ../renewals
  - ../http-checker: compile-only
settings:
  kotlin:
    version: 2.5.0
    freeCompilerArgs:
      - "-Xplugin=build/artifacts/CompiledJvmArtifact/http-checkerjvm/kotlin-output,build/artifacts/CompiledJvmArtifact/http-checkerjvm/resources-output"
""")


def verify_diagnostics(root):
    import re
    result = subprocess.run(["./kotlin", "build", "-m", "probe", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    wanted = {n for n, line in enumerate((here / "Probe.kt").read_text().splitlines(), 1) if "// warn" in line}
    found = {int(n) for n in re.findall(r"Probe\.kt:(\d+):", result.stdout)}
    if result.returncode or wanted != found or result.stdout.count("This either block handles Any") != len(wanted):
        raise SystemExit(result.stdout + f"\nExpected broad Either warnings on {wanted}, got {found}")
    print("Verified warnings on the two inferred Any cases and the broad expected result", flush=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        fluent["check"](root, here, (
            "generated clients", "property names", "a reusable path", "a built path",
            "zero and nine", "duplicate names", "a missing capture", "access and operation",
            "OpenAPI inherits", "an ambiguous response", "a local malformed response", "a shared request",
            "one application", "a workflow", "separate contexts", "ordinary groups", "identical payload",
            "shared cases", "two siblings", "OpenAPI stays narrow", "one malformed", "overlapping cases",
            "independent module", "handwritten dispatch",
            "split failures", "one local", "planned extension", "all representations", "lookup then renewal",
            "explicit result type", "same status", "two independent operations", "a generated constructor",
            "both Arrow builders", "endpoint supplies", "recover selects", "two context lookup",
            "explicit forwarding", "common parent", "attempt preserves",
        ), prepare=project)
        verify_diagnostics(root)
