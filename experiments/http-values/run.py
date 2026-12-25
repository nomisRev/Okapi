"""Compare the contracts with a disposable copy of HTTP and the box office model."""
from pathlib import Path
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
repo = here.parents[1]
modules = here.parent / "app-observation/modules"


def check(root):
    shutil.copy2(repo / "kotlin", root)
    (root / "project.yaml").write_text("modules:\n  - http\n  - values\n")
    shutil.copytree(repo / "http/src", root / "http/src")
    descriptor = (repo / "http/module.yaml").read_text().split("\nplugins:")[0]
    (root / "http/module.yaml").write_text(descriptor)
    shutil.copy2(modules / "http/src/Api.kt", root / "http/src")
    # Give the fluent stages the same final constructor as Endpoint in this copy.
    endpoint = root / "http/src/Endpoint.kt"
    endpoint.write_text(endpoint.read_text().replace("private fun <I, E, O> endpoint(", "internal fun <I, E, O> endpoint("))
    shutil.copy2(here / "Fluent.kt", root / "http/src")

    values = root / "values"
    (values / "src").mkdir(parents=True)
    (values / "test").mkdir()
    api = modules / "box-office-api"
    descriptor = (api / "module.yaml").read_text().split("    ksp:")[0]
    (values / "module.yaml").write_text(descriptor + "\ntest-dependencies:\n  - org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0\n")
    shutil.copy2(api / "src/Api.kt", values / "src")
    for name in ("Contracts.kt", "Group.kt"):
        shutil.copy2(here / name, values / "src")
    shutil.copy2(here / "ValuesTest.kt", values / "test")
    for platform in ("jvm", "wasmJs", "macosArm64"):
        result = subprocess.run(["./kotlin", "test", "-m", "values", "-p", platform], cwd=root,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        cases = ("every spelling", "two mounts", "delegation keeps", "fluent calls", "a parent capture")
        if result.returncode or not all(case in result.stdout for case in cases):
            raise SystemExit(result.stdout + f"\nFailed to verify all examples on {platform}")
        print(f"{platform}: {len(cases)} tests passed", flush=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        check(Path(directory))
