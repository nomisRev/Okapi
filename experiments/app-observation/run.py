"""Build the portable checks and the application experiment in an isolated project."""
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


def instruments(root):
    # The common module depends only on the Kotlin standard library.
    with (root / "project.yaml").open("a") as project:
        project.write("  - observability\n  - smoke\n")
    lib = root / "observability"
    (lib / "src").mkdir(parents=True)
    shutil.copy2(here / "observability.yaml", lib / "module.yaml")
    shutil.copy2(here / "Instruments.kt", lib / "src")
    shutil.copy2(here / "ErrorClassifier.kt", lib / "src")
    # Kotlin Toolchain 0.15 has no WASI test task. Run its generated Node entry point.
    smoke = root / "smoke"
    (smoke / "src").mkdir(parents=True)
    shutil.copy2(here / "CounterExample.kt", smoke / "src/Main.kt")
    shutil.copy2(here / "AttributeExample.kt", smoke / "src")
    (smoke / "module.yaml").write_text("""product: wasm-wasi/app
dependencies:
  - ../observability
settings:
  kotlin:
    version: 2.5.0
    freeCompilerArgs: ["-XXLanguage:+CollectionLiterals"]
""")
    kotlin(root, "build", "-m", "smoke")
    entry, = (root / "build/artifacts/CompiledWebArtifact").glob("smokewasmWasi*/kotlin-output/smoke.mjs")
    output = subprocess.check_output(["node", str(entry)], text=True, cwd=entry.parent)
    if "Typed counters passed" not in output or "Typed attributes passed" not in output:
        raise SystemExit(output)
    print("wasmWasi: typed counters and attributes passed under Node", flush=True)


def check(root, common, agent):
    if common:
        shutil.copy2(repo / "kotlin", root)
        shutil.copytree(repo / "http", root / "http", ignore=shutil.ignore_patterns("build", ".kotlin", "test*"))
        module = root / "http/module.yaml"
        module.write_text(module.read_text().split("\nplugins:")[0])
        (root / "project.yaml").write_text("modules:\n  - http\n")
    else:
        helpers = runpy.run_path(str(here / "host.py"))
        helpers["project"](root)
        for suite in (root / "http").glob("test*"):
            suite.rename(root / ("original-http-" + suite.name))
    tests = root / "http/test"
    tests.mkdir()
    instruments(root)
    module = root / "http/module.yaml"
    module.write_text(module.read_text().replace("test-dependencies:\n", "test-dependencies:\n  - ../observability\n"))
    for name in ["Routes.kt", "RouteTesting.kt", "RunHttpTest.kt", "RouteTest.kt", "RaiseSpan.kt", "CounterExample.kt", "CounterTest.kt", "AttributeExample.kt"]:
        shutil.copy2(here / name, tests)
    expected_cases = ["one route through its endpoint", "routes compose", "one counter description", "span descriptions preserve"]
    if common:
        shutil.copy2(here / "UninstrumentedClient.kt", tests)
    else:
        subprocess.run(["patch", "-p1", "-s", "-i", str(here / "status.patch")], cwd=root, check=True)
        for name in ["HttpErrors.kt", "ReasonPolicyTest.kt", "Installation.kt", "TestTrace.kt", "RecordedTrace.kt", "TestTraceTest.kt"]:
            shutil.copy2(here / name, tests)
        expected_cases += ["a case label survives transforms", "a typed snapshot distinguishes", "a snapshot keeps exact counts", "a failed route check", "client test histories", "a cancelled call is distinct"]
    for platform in ["jvm", "wasmJs", "macosArm64"]:
        output = kotlin(root, "test", "-m", "http", "-p", platform)
        if not all(case in output for case in expected_cases):
            raise SystemExit(output + "\nMissing route tests")
        print(f"{platform}: routes, spans and counters passed", flush=True)
    if common:
        return

    subprocess.run(["patch", "-p1", "-s", "-i", str(here / "capture.patch")], cwd=root, check=True)
    subprocess.run(["patch", "-p1", "-s", "-i", str(here / "tracing.patch")], cwd=root, check=True)
    app = root / "invitations"
    for patch in ["scope.patch", "middleware.patch"]:
        subprocess.run(["patch", "-p1", "-s", "-i", str(here / patch)], cwd=root, check=True)
    for name in ["Routes.kt", "Server.kt", "Installation.kt", "RaiseSpan.kt", "HttpErrors.kt", "Health.kt",
                 "RouteTesting.kt", "ApplicationTesting.kt", "TestTrace.kt", "RecordedTrace.kt"]:
        shutil.copy2(here / name, root / "edge/src")
    shutil.copy2(here / "Micrometer.kt", root / "http-micrometer/src/Counters.kt")
    shutil.copy2(here / "OpenTelemetry.kt", root / "http-otel/src")
    for name in ["ReasonExample.kt", "Main.kt", "ManagedMain.kt"]:
        shutil.copy2(here / name, app / "src")
    (app / "test").mkdir()
    for test in here.glob("*Test.kt"):
        if test.name not in {"RunHttpTest.kt", "RouteTest.kt", "TestTraceTest.kt", "ReasonPolicyTest.kt", "CounterTest.kt"}:
            shutil.copy2(test, app / "test")
    module = app / "module.yaml"
    output = kotlin(root, "test", "-m", "invitations")
    if not re.search(r"\[\s*50 tests successful", output):
        raise SystemExit(output + "\nExpected all 50 Jupiter tests")
    print("Jupiter: 50 tests passed", flush=True)

    settings = {"DATABASE_URL": "jdbc:h2:mem:app", "ISSUER": "https://id.example.com"}
    invalid = subprocess.run(["./kotlin", "run", "-m", "invitations"], cwd=root,
                             env={**os.environ, **settings, "PORT": "bad", "INVITATION_LIFETIME": "-1h"},
                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=90)
    if (invalid.returncode != 78 or "PORT in environment" not in invalid.stdout
            or "INVITATION_LIFETIME in environment" not in invalid.stdout or "HikariPool-" in invalid.stdout):
        raise SystemExit(invalid.stdout + "\nExpected both problems before opening the pool")
    port = helpers["free"]()

    def requests():
        assert helpers["call"](port, "/health/ready") == (200, '{"serving":true,"database":true}')
        assert helpers["call"](port, "/invitations/1") == (404, '{"what":"invitation 1"}')

    log = helpers["program"](root, "invitations", port, settings, requests)
    helpers["in_order"](log, ["the server has stopped", "the jobs have ended", "Shutdown completed"])
    print("Netty: validated startup, served a typed error and closed Hikari after the jobs", flush=True)

    # The second launcher explicitly owns the registry and opts in to serving its scrape.
    original = module.read_text()
    try:
        module.write_text(original.replace("mainClass: invitations.MainKt", "mainClass: managed.ManagedMainKt"))
        invalid = subprocess.run(["./kotlin", "run", "-m", "invitations"], cwd=root,
                                 env={**os.environ, **settings, "PORT": "bad"},
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=90)
        if invalid.returncode != 78 or "opened registry" in invalid.stdout:
            raise SystemExit(invalid.stdout + "\nExpected validation before acquisition")
        port = helpers["free"]()

        def measured():
            requests()
            status, body = helpers["call"](port, "/metrics")
            assert status == 200 and 'uri="/invitations/{id}"' in body, body

        log = helpers["program"](root, "invitations", port, settings, measured)
        helpers["in_order"](log, ["opened registry", "listening on", "the server has stopped",
                                  "the jobs have ended", "Shutdown completed", "closed registry"])
        assert log.count("closed registry") == 1
        print("Netty: scraped Prometheus and closed the registry once after Hikari", flush=True)
    finally:
        module.write_text(original)

    if agent:
        check_agent = runpy.run_path(str(here / "agent.py"))["check_agent"]
        for enabled in ["true", "false"]:
            check_agent(root, helpers, agent, settings, enabled)

    bad = app / "test/Wrong.kt"
    shutil.copy2(here / "Wrong.kt", bad)
    try:
        output = kotlin(root, "test", "-m", "invitations", reject=True)
        expected = {"6", "9", "14", "19", "23", "28", "29", "30", "31", "39", "43", "48", "50", "57", "60", "62", "65", "70", "73", "76", "82", "84", "86", "88", "91", "93", "100", "107", "112", "113", "117"}
        if (set(re.findall(r"Wrong.kt:(\d+):", output)) != expected
                or output.count("The server owns this scope.") != 4
                or output.count("cannot be called in this context with an implicit receiver") != 4):
            raise SystemExit(output + "\nMissing or unexpected diagnostic")
        print("Compiler: rejected 31 mistakes including implicit application resources in handlers")
    finally:
        bad.rename(root / "Wrong.kt")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--common", action="store_true", help="just the portable tests on the unpatched library")
    parser.add_argument("--agent", type=Path, help="path to the OpenTelemetry Java agent 2.34.0 jar")
    parser.add_argument("--keep", type=Path)
    args = parser.parse_args()
    if args.keep:
        args.keep.mkdir(parents=True)
        check(args.keep.resolve(), args.common, args.agent)
    else:
        with tempfile.TemporaryDirectory() as tmp:
            check(Path(tmp), args.common, args.agent)
