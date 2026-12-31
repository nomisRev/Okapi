"""Build the experiment against this checkout without changing its project or sources."""
from pathlib import Path
import argparse
import re
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
repo = here.parents[1]
libraries = ["http", "http-netty", "http-jwt", "kmp-jwt", "http-oauth", "http-oidc", "http-ksp"]
modules = ["api", "app", "app-oidc", "app-test", "festival", "night"]


def prepare(root):
    shutil.copy2(repo / "kotlin", root)
    (root / "project.yaml").write_text("modules:\n" + "".join(f"  - {name}\n" for name in sorted(libraries + modules)))
    for name in libraries:
        target = root / name
        target.mkdir()
        descriptor = (repo / name / "module.yaml").read_text()
        descriptor = re.sub(r"(?m)^(?:plugins|test-dependencies[^:]*):[^\n]*\n(?:[ \t][^\n]*\n|\n)*", "", descriptor)
        (target / "module.yaml").write_text(descriptor)
        for src in (repo / name).glob("src*"):
            shutil.copytree(src, target / src.name)
    for patch in ("paths", "telemetry", "files"):
        subprocess.run(["patch", "-p1", "-s", "-i", str(here / f"http/{patch}.patch")], cwd=root, check=True)
    for src in (here / "http").glob("*.kt"):
        shutil.copy2(src, root / "http/src")
    shutil.copy2(here / "ksp/ClientProcessor.kt", root / "http-ksp/src")
    service = root / "http-ksp/resources/META-INF/services/com.google.devtools.ksp.processing.SymbolProcessorProvider"
    service.parent.mkdir(parents=True)
    service.write_text("http.ksp.PartsProvider\nhttp.ksp.ClientProvider\n")
    for name in modules:
        shutil.copytree(here / name, root / name)


def check_types(root):
    fixture = here / "checks/Rejected.kt"
    # An unrelated error (for example a missing import) must not satisfy a handler check.
    expected = {i: line.partition("// reject")[2].lstrip(": ")
                for i, line in enumerate(fixture.read_text().splitlines(), 1) if "// reject" in line}
    shutil.copy2(fixture, root / "festival/src")
    result = subprocess.run(["./kotlin", "build", "-m", "festival", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    diagnostics = {}
    for error in result.stdout.split("ERROR: ")[1:]:
        location = re.search(r"festival/src/Rejected\.kt:(\d+):", error)
        if location:
            diagnostics.setdefault(int(location[1]), []).append(error.splitlines()[0])
    if (not result.returncode or diagnostics.keys() != expected.keys() or not expected or
            any(not any(reason in message for message in diagnostics[line]) for line, reason in expected.items())):
        print(result.stdout)
        raise SystemExit("Expected a compiler error on each marked line only")
    print(f"Verified {len(expected)} rejected calls")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--test", action="store_true", help="run the integration tests and exit")
    mode.add_argument("--platform", choices=["jvm", "wasmJs", "macosArm64"], help="compile only the portable services and their dependencies")
    mode.add_argument("--check-types", action="store_true", help="check the deliberately invalid client and session calls")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="night-tide-") as work:
        prepare(Path(work))
        if args.check_types:
            check_types(Path(work))
            raise SystemExit(0)
        task = ["test", "-m", "night", "-p", "jvm"] if args.test else ["run", "-m", "night"]
        if args.platform:
            task = ["build", "-m", "festival", "-p", args.platform]
        try:
            raise SystemExit(subprocess.call(["./kotlin", *task], cwd=work))
        except KeyboardInterrupt:
            pass
