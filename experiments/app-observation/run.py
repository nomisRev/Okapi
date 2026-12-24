"""Run the common route checks and, with app-stack present, the JVM tracing experiment."""
import argparse
import os
from pathlib import Path
import re
import runpy
import shutil
import subprocess
import tempfile

here = Path(__file__).resolve().parent
repo = here.parents[1]


def kotlin(root, *args, reject=False):
    result = subprocess.run(["./kotlin", *args], cwd=root, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, text=True)
    if bool(result.returncode) != reject:
        raise SystemExit(result.stdout + f"\nUnexpected result for {args}")
    return result.stdout


def check(root, common):
    if common:
        shutil.copy2(repo / "kotlin", root)
        shutil.copytree(repo / "http", root / "http", ignore=shutil.ignore_patterns("build", ".kotlin", "test*"))
        module = root / "http/module.yaml"
        module.write_text(module.read_text().split("\nplugins:")[0])
        (root / "project.yaml").write_text("modules:\n  - http\n")
    else:
        helpers = runpy.run_path(str(here.parent / "app-compose/run.py"))["prepare"](root)
        for suite in (root / "http").glob("test*"):
            suite.rename(root / ("original-http-" + suite.name))
    tests = root / "http/test"
    tests.mkdir()
    shutil.copy2(here / "Instruments.kt", root / "http/src")
    for name in ["Routes.kt", "RouteTesting.kt", "RouteTest.kt"]:
        shutil.copy2(here / name, tests)
    for platform in ["jvm", "wasmJs", "macosArm64"]:
        output = kotlin(root, "test", "-m", "http", "-p", platform)
        if "one route through its endpoint" not in output or "routes compose" not in output:
            raise SystemExit(output + "\nMissing route tests")
        print(f"{platform}: both route tests passed", flush=True)
    if common:
        return

    app = root / "invitations"
    (app / "test").rename(root / "compose-tests")
    (app / "test").mkdir()
    for name in ["Routes.kt", "Server.kt", "OpenTelemetry.kt", "Main.kt"]:
        shutil.copy2(here / name, app / "src")
    for name in ["RouteTesting.kt", "ApplicationTesting.kt", "TraceTest.kt", "InvitationsTest.kt",
                 "MetricsTest.kt", "UploadTest.kt"]:
        shutil.copy2(here / name, app / "test")
    module = app / "module.yaml"
    extension = "  - io.opentelemetry:opentelemetry-extension-kotlin:1.68.0\n"
    contents = module.read_text().replace(extension, "").replace("dependencies:\n", "dependencies:\n" + extension, 1)
    module.write_text(contents.replace("test-dependencies:\n", """test-dependencies:
  - org.junit.jupiter:junit-jupiter:6.1.0
  - org.jetbrains.kotlin:kotlin-reflect:2.5.0
"""))
    output = kotlin(root, "test", "-m", "invitations")
    if not re.search(r"\[\s*12 tests successful", output):
        raise SystemExit(output + "\nExpected all twelve Jupiter tests")
    print("Jupiter: twelve suspending tests passed", flush=True)

    settings = {"DATABASE_URL": "jdbc:h2:mem:app", "ISSUER": "https://id.example.com"}
    invalid = subprocess.run(["./kotlin", "run", "-m", "invitations"], cwd=root,
                             env={**os.environ, **settings, "PORT": "bad", "INVITATION_LIFETIME": "-1h"},
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=90)
    if (invalid.returncode != 78 or "PORT in environment" not in invalid.stdout
            or "INVITATION_LIFETIME in environment" not in invalid.stdout or "HikariPool-" in invalid.stdout):
        raise SystemExit(invalid.stdout + "\nExpected both problems before opening the pool")
    port = helpers["free"]()

    def requests():
        assert helpers["call"](port, "/invitations/1") == (404, '{"what":"invitation 1"}')

    log = helpers["program"](root, "invitations", port, settings, requests)
    helpers["in_order"](log, ["the server has stopped", "the jobs have ended", "Shutdown completed"])
    print("Netty: validated startup, served a typed error and closed Hikari after the jobs", flush=True)

    bad = app / "test/Wrong.kt"
    shutil.copy2(here / "Wrong.kt", bad)
    try:
        output = kotlin(root, "test", "-m", "invitations", reject=True)
        expected = {"5", "8", "13", "18", "22", "27", "28", "29", "30", "38"}
        if (set(re.findall(r"Wrong.kt:(\d+):", output)) != expected
                or output.count("The server owns this scope.") != 4):
            raise SystemExit(output + "\nMissing or unexpected diagnostic")
        print("Compiler: rejected all ten mistakes including four direct cancellations")
    finally:
        bad.rename(root / "Wrong.kt")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--common", action="store_true", help="just the portable tests on the unpatched library")
    parser.add_argument("--keep", type=Path)
    args = parser.parse_args()
    if args.keep:
        args.keep.mkdir(parents=True)
        check(args.keep.resolve(), args.common)
    else:
        with tempfile.TemporaryDirectory() as tmp:
            check(Path(tmp), args.common)
