#!/usr/bin/env python3
"""Test a scoped-response prototype without changing the library's published surface."""
import argparse
import io
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile

from adapters import adapters, matrix

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
BASE_REVISION = "e872df5"


def prepare(destination):
    # Freeze the tested library baseline so this control survives later API integration.
    archive = subprocess.check_output(["git", "archive", BASE_REVISION], cwd=ROOT)
    with tarfile.open(fileobj=io.BytesIO(archive)) as files:
        files.extractall(destination, filter="data")
    target = destination / "http/src/EndpointInterpreters.kt"
    target.write_text(target.read_text() + adapters())
    for name in ["ScopedResponseTest.kt", "ScopedExample.kt"]:
        shutil.copy2(HERE / name, destination / "http/test" / name)
    control = destination / "http/test/EndpointMatrixTest.kt"
    (destination / "http/test/EndpointScopedMatrixTest.kt").write_text(matrix(control.read_text()))
    engine = destination / "http-engine-tests/src/EndpointsContract.kt"
    source = engine.read_text().replace("import http.routes", "import http.exchange\nimport kotlinx.coroutines.flow.take\nimport http.routes")
    end = source.rfind("\n}")
    engine.write_text(source[:end] + "\n" + (HERE / "EngineTest.kt.inc").read_text() + source[end:])
    misuse = destination / "example/test/MisuseTest.kt"
    source = misuse.read_text()
    anchor = "    }\n\n    private val prelude ="
    assert source.count(anchor) == 1
    misuse.write_text(source.replace(anchor, (HERE / "Checks.kt.inc").read_text() + "\n" + anchor))
    return destination


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", type=Path, help="Use a new empty directory and retain it")
    parser.add_argument("--prepare-only", action="store_true")
    parser.add_argument("--all", action="store_true", help="Run the complete project suite, including engines and compiler fixtures")
    parser.add_argument("-p", "--platform", action="append", default=[])
    args = parser.parse_args()
    project = args.project or Path(tempfile.mkdtemp(prefix="scoped-response-"))
    if args.project:
        project.mkdir(parents=True, exist_ok=True)
        if any(project.iterdir()):
            parser.error("--project must be empty")
    prepare(project)
    print(f"Prototype checkout: {project}", flush=True)
    if not args.prepare_only:
        command = ["./kotlin", "test"]
        if not args.all:
            command += ["-m", "http", "--include-classes=http.ScopedResponseTest", "--include-classes=http.EndpointScopedMatrixTest"]
        for platform in args.platform:
            command += ["-p", platform]
        log = project / "scoped-test.log"
        with log.open("w") as output:
            result = subprocess.run(command, cwd=project, stdout=output, stderr=subprocess.STDOUT)
        print(f"Exit {result.returncode}; log: {log}", flush=True)
        if result.returncode:
            print(log.read_text()[-16000:])
        raise SystemExit(result.returncode)
