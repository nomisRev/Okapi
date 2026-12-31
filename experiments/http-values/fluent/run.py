"""Compile the DSL and a generated client in a disposable copy of HTTP."""
from pathlib import Path
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
repo = here.parents[2]


def project(root, variant=here):
    shutil.copy2(repo / "kotlin", root)
    (root / "project.yaml").write_text("modules:\n  - api\n  - consumer\n  - http\n  - http-ksp\n  - http-json-schema\n  - http-openapi\n")
    for name in ("http", "http-json-schema", "http-openapi", "http-ksp"):
        if name == "http-ksp":
            (root / name / "src").mkdir(parents=True)
        else:
            for source in (repo / name).glob("src*"):
                shutil.copytree(source, root / name / source.name)
        descriptor = (repo / name / "module.yaml").read_text().split("\nplugins:")[0]
        if name == "http-ksp":
            descriptor = descriptor.split("\ntest-dependencies:")[0]
        (root / name / "module.yaml").write_text(descriptor)
    subprocess.run(["patch", "-p1", "-s", "-i", str(here / "paths.patch")], cwd=root, check=True)
    shutil.copy2(here / "Dsl.kt", root / "http/src")
    shutil.copy2(variant / "SecuredDsl.kt", root / "http/src")
    if variant == here:
        shutil.copy2(here / "Session.kt", root / "http/src")
    shutil.copy2(repo / "experiments/app-observation/modules/http/src/SecuredBinding.kt", root / "http/src")
    (root / "http/test").mkdir()
    shutil.copy2(repo / "http/test/PathTest.kt", root / "http/test")
    shutil.copy2(repo / "http/test/Wire.kt", root / "http/test")
    shutil.copy2(variant / "Api.kt", root / "http/test")
    shutil.copy2(variant / "ClientProcessor.kt", root / "http-ksp/src")
    shutil.copytree(repo / "http-ksp/resources", root / "http-ksp/resources")
    service = root / "http-ksp/resources/META-INF/services/com.google.devtools.ksp.processing.SymbolProcessorProvider"
    service.write_text("http.ksp.ClientProvider\n")

    (root / "api/src").mkdir(parents=True)
    shutil.copy2(variant / "Api.kt", root / "api/src")
    api = repo / "experiments/app-observation/modules/box-office-api/module.yaml"
    shutil.copy2(api, root / "api")
    (root / "consumer/test").mkdir(parents=True)
    descriptor = api.read_text().split("    ksp:")[0].replace("../http: exported", "../api\n  - ../http-openapi")
    (root / "consumer/module.yaml").write_text(descriptor + "\ntest-dependencies:\n  - org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0\n")
    shutil.copy2(here / "DslTest.kt", root / "consumer/test")
    for test in variant.glob("*Test.kt"):
        if test.name != "DslTest.kt":
            shutil.copy2(test, root / "consumer/test")


def without_generator(root):
    result = subprocess.run(["./kotlin", "test", "-m", "http", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if result.returncode or "a path under a prefix" not in result.stdout:
        raise SystemExit(result.stdout + "\nFailed to verify the API without KSP")
    print("The API compiled without KSP and the existing JVM path tests passed", flush=True)


def check(root, variant=here, cases=None, prepare=project):
    prepare(root, variant)
    without_generator(root)
    cases = cases or ("generated clients", "property names", "a reusable path", "a built path",
             "zero and nine", "duplicate names", "a missing capture", "access and operation",
             "OpenAPI inherits", "an ambiguous response", "a local malformed response", "a shared request",
             "a flat application error", "a session handles", "literal paths")
    for platform in ("jvm", "wasmJs", "macosArm64"):
        result = subprocess.run(["./kotlin", "test", "-m", "consumer", "-p", platform], cwd=root,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        if result.returncode or not all(case in result.stdout for case in cases):
            raise SystemExit(result.stdout + f"\nFailed to verify {platform}")
        print(f"{platform} passed all {len(cases)} tests", flush=True)
        if platform == "jvm":
            src = root / "consumer/src"
            src.mkdir()
            wrong = src / "Wrong.kt"
            shutil.copy2(variant / wrong.name, wrong)
            result = subprocess.run(["./kotlin", "build", "-m", "consumer", "-p", platform], cwd=root,
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
            rejected = [n for n, line in enumerate(wrong.read_text().splitlines(), 1) if "// reject" in line]
            if not result.returncode or any(f"Wrong.kt:{n}:" not in result.stdout for n in rejected):
                raise SystemExit(result.stdout + "\nExpected one diagnostic per incorrect expression")
            wrong.unlink()
            print(f"Kotlin rejected {len(rejected)} invalid expressions", flush=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        check(Path(directory))
