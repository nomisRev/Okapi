"""Check whether common Kotlin can call a constructor generated in the same module."""
from pathlib import Path
import shutil
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[4]


def build(root, platform):
    return subprocess.run(["./kotlin", "build", "-m", "api", "-p", platform], cwd=root,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)


def check(root):
    shutil.copy2(REPO / "kotlin", root)
    for name in ("http", "compiler/http-ksp"):
        shutil.copytree(REPO / name, root / name, ignore=shutil.ignore_patterns("build", ".kotlin"))
    http = root / "http/module.yaml"
    http.write_text(http.read_text().split("\nplugins:")[0])
    shutil.copytree(HERE / "api", root / "api")
    (root / "project.yaml").write_text("modules:\n  - http\n  - compiler/http-ksp\n  - api\n")
    generated = {}
    for platform in ("jvm", "wasmJs"):
        result = build(root, platform)
        if result.returncode == 0:
            raise RuntimeError(f"{platform} now resolves the generated constructor. Review the workaround.")
        if "unresolved reference 'bookingerror'" not in result.stdout.lower():
            raise RuntimeError(result.stdout)
        output = root / "build/generated/api" / platform / "src/ksp/kotlin/tickets/CasesOfBookingError.kt"
        generated[platform] = output.read_bytes()
        print(f"{platform} generated {output.name} but common code could not resolve it.", flush=True)
    if generated["jvm"] != generated["wasmJs"]:
        raise RuntimeError("The generated constructors differ across targets.")
    # Control only. Compile the exact same generated declaration in the common source set.
    shutil.rmtree(root / "build")
    module = root / "api/module.yaml"
    module.write_text(module.read_text().split("    ksp:")[0])
    (root / "api/src/CasesOfBookingError.kt").write_bytes(generated["jvm"])
    for platform in generated:
        result = build(root, platform)
        if result.returncode:
            raise RuntimeError(result.stdout)
        print(f"{platform} compiled the same constructor in common code.", flush=True)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as work:
        check(Path(work))
