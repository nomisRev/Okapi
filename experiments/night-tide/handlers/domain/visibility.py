"""Reproduce platform-only KSP output, then check identical output as common source.

The second phase is a diagnostic control, not a KSP integration fix. Nothing is
copied back into the repository. Pass --keep to retain the project and build logs.
"""
from pathlib import Path
import argparse
import re
import runpy
import shutil
import subprocess
import tempfile

probe = runpy.run_path(str(Path(__file__).with_name("run.py")))


def single_module(root):
    probe["prepare"](root)
    (root / "model/src/Model.kt").rename(root / "api/src/Model.kt")
    probe["edit"](root / "api/module.yaml", ("../model: exported", "../http: exported"))
    probe["edit"](root / "project.yaml", ("  - model\n", ""))
    shutil.rmtree(root / "model")


def generated(root, platform):
    base = root / f"build/generated/api/{platform}/src/ksp/kotlin"
    return {path.relative_to(base): path.read_bytes() for path in base.rglob("*.kt")}


def reproduce(root, platform):
    result = subprocess.run(["./kotlin", "build", "-m", "api", "-p", platform], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    (root / f"visibility-{platform}.log").write_text(result.stdout)
    errors = re.findall(r"ERROR: (.*)", result.stdout)
    expected = ["unresolved reference 'BookingError'", "fun errors(status: Int)", "Task ':api:compile"]
    if result.returncode == 0 or len(errors) != len(expected) or any(
        text.lower() not in error.lower() for text, error in zip(expected, errors)
    ):
        raise RuntimeError(result.stdout)
    source = generated(root, platform)[Path("tickets/CasesOfBookingError.kt")].decode()
    assert "unknownHold: http.StatusCase<*>" in source
    assert "rejected: http.Case<tickets.BookingError.Rejected>" in source
    assert "only(unknownHold, Case0)" in source
    print(f"Verified {platform}: constructor emitted but inaccessible from common source.", flush=True)


def common_control(root):
    jvm, wasm = generated(root, "jvm"), generated(root, "wasmJs")
    assert jvm and jvm == wasm, "Platform outputs differ; do not promote them to common."
    for relative, content in jvm.items():
        target = root / "api/src/generated" / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content)
    probe["edit"](root / "api/module.yaml", ("    ksp:\n      processors:\n        - ../http-ksp\n", ""))
    # No stale platform classes or generated files may make the control pass.
    shutil.rmtree(root / "build")
    subprocess.run(["./kotlin", "test", "-m", "night", "-p", "jvm"], cwd=root, check=True)
    subprocess.run(["./kotlin", "build", "-m", "festival", "-p", "wasmJs"], cwd=root, check=True)
    probe["check_types"](root, False)
    probe["check_types"](root, True)
    print("Common-source control passed. Native same-module KSP visibility remains blocked.", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--keep", action="store_true")
    args = parser.parse_args()
    root = Path(tempfile.mkdtemp(prefix="night-tide-visibility-"))
    print(root, flush=True)
    try:
        single_module(root)
        for platform in ["jvm", "wasmJs"]:
            reproduce(root, platform)
        common_control(root)
    finally:
        if not args.keep:
            shutil.rmtree(root)
