"""Check the method DSL without code generation and the compiler diagnostics for the generated clients."""
from pathlib import Path
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
repo = here.parents[1]


def check(root):
    runpy.run_path(str(here / "host.py"))["project"](root)
    kotlin = runpy.run_path(str(here / "run.py"))["kotlin"]
    shutil.copytree(repo / "http-checker", root / "http-checker", ignore=shutil.ignore_patterns("build", ".kotlin"))
    subprocess.run(["patch", "-p1", "-s", "-i", str(here / "checker.patch")], cwd=root, check=True)
    with (root / "project.yaml").open("a") as project:
        project.write("  - http-checker\n  - standalone\n")
    src = root / "standalone/src"
    src.mkdir(parents=True)
    (src.parent / "module.yaml").write_text("""product: jvm/lib
dependencies:
  - ../http: exported
  - ../http-checker: compile-only
settings:
  kotlin:
    version: 2.5.0
    serialization: enabled
    freeCompilerArgs:
      - "-XXLanguage:+CompanionBlocks"
      - "-XXLanguage:+CollectionLiterals"
      - "-Xplugin=build/artifacts/CompiledJvmArtifact/http-checkerjvm/kotlin-output,build/artifacts/CompiledJvmArtifact/http-checkerjvm/resources-output"
""")
    shutil.copy2(root / "box-office-api/src/Api.kt", src)
    shutil.copy2(root / "box-office/src/Scenario.kt", src)
    kotlin(root, "build", "-m", "standalone")
    print("The API and purchase flow compiled with the checker and without KSP", flush=True)

    # The same client module now imports the separately compiled API with generated bindings.
    (src / "Api.kt").rename(root / "Api.kt")
    module = src.parent / "module.yaml"
    module.write_text(module.read_text().replace("../http: exported", "../box-office-api: exported"))
    shutil.copy2(here / "WrongClient.kt", src)
    output = kotlin(root, "build", "-m", "standalone", reject=True)
    for line in [6, 9, 10, 11, 14]:
        if f"WrongClient.kt:{line}:" not in output:
            raise SystemExit(output + f"\nExpected a diagnostic on line {line}")
    if "The capture 'id' is not used" not in output:
        raise SystemExit(output + "\nMissing capture diagnostic")
    print("Rejected a lost capture, unhandled error, escaping stream, wrong service and swapped clients")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp:
        check(Path(tmp))
