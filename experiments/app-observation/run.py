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
modules = here / "modules"
examples = modules / "http-app-test/test"


def kotlin(root, *args, reject=False):
    result = subprocess.run(["./kotlin", *args], cwd=root, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, text=True)
    if bool(result.returncode) != reject:
        raise SystemExit(result.stdout + f"\nUnexpected result for {args}")
    return result.stdout


def instruments(root):
    # The common module depends only on the Kotlin standard library.
    with (root / "project.yaml").open("a") as project:
        project.write("  - smoke\n")
    # Kotlin Toolchain 0.15 has no WASI test task. Run its generated Node entry point.
    smoke = root / "smoke"
    (smoke / "src").mkdir(parents=True)
    shutil.copy2(examples / "CounterExample.kt", smoke / "src/Main.kt")
    shutil.copy2(examples / "AttributeExample.kt", smoke / "src")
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
        shutil.copytree(modules / "observability", root / "observability")
        (root / "project.yaml").write_text("modules:\n  - http\n  - observability\n")
    else:
        helpers = runpy.run_path(str(here / "host.py"))
        helpers["project"](root)
        for suite in (root / "http").glob("test*"):
            suite.rename(root / ("original-http-" + suite.name))
    instruments(root)
    target = "http" if common else "http-app-test"
    cases = ["one route through its endpoint", "routes compose", "one counter description", "span descriptions preserve"]
    if common:
        module = root / "http/module.yaml"
        module.write_text(module.read_text().replace("test-dependencies:\n", "test-dependencies:\n  - ../observability\n"))
        tests = root / "http/test"
        tests.mkdir()
        for src, files in [
            (examples, ["RouteTest.kt", "CounterExample.kt", "CounterTest.kt", "AttributeExample.kt"]),
            (modules / "http-app/src", ["Routes.kt", "RaiseSpan.kt"]),
            (modules / "http-app-test/src", ["RouteTesting.kt", "RunHttpTest.kt"]),
            (here, ["UninstrumentedClient.kt"]),
        ]:
            for name in files:
                shutil.copy2(src / name, tests)
    else:
        cases += ["a case label survives transforms", "a typed snapshot distinguishes", "a snapshot keeps exact counts",
                  "a failed route check", "client test histories", "a cancelled call is distinct",
                  "one application can be served", "failed startup closes the listener"]
    for platform in ["jvm", "wasmJs", "macosArm64"]:
        output = kotlin(root, "test", "-m", target, "-p", platform)
        if not all(case in output for case in cases):
            raise SystemExit(output + "\nMissing portable tests")
        print(f"{platform}: {target} tests passed", flush=True)
        if not common:
            output = kotlin(root, "test", "-m", "box-office", "-p", platform)
            tickets = ["competing orders", "a racing retry", "the deadline frees",
                       "a cancelled or refused quote", "a supplied inventory", "two upstreams share", "origin mismatches",
                       "a generated client", "a secured stream binds", "method syntax keeps"]
            if not all(case in output for case in tickets):
                raise SystemExit(output + "\nMissing ticket tests")
            print(f"{platform}: box-office tests passed", flush=True)
    if common:
        return

    if "Netty ticket scenario passed" not in kotlin(root, "run", "-m", "box-office-jvm"):
        raise SystemExit("Missing Netty ticket scenario")
    kotlin(root, "build", "-m", "box-office-node")
    entry, = (root / "build/artifacts/CompiledWebArtifact").glob("box-office-nodewasmJs*/kotlin-output/box-office-node.mjs")
    output = subprocess.check_output(["node", str(entry)], text=True, cwd=entry.parent, timeout=60)
    if "Node and Fetch ticket scenarios passed" not in output:
        raise SystemExit(output + "\nMissing Node and Fetch ticket scenarios")
    print("Netty, Node and Fetch ticket scenarios passed", flush=True)

    app = root / "invitations"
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

    # Exercise the actual JVM compilation classpath, including transitive exports.
    for name, folder, fixture in [("http-engine", "src@jvm", "Boundary.kt"), ("http-app", "src@jvm", "LauncherBoundary.kt")]:
        boundary = root / name / folder / fixture
        boundary.parent.mkdir(exist_ok=True)
        shutil.copy2(here / fixture, boundary)
        try:
            output = kotlin(root, "build", "-m", name, "-p", "jvm", reject=True)
            imports = {str(i) for i, line in enumerate(boundary.read_text().splitlines(), 1) if line.startswith("import ")}
            if set(re.findall(re.escape(fixture) + r":(\d+):", output)) != imports or output.count("Unresolved reference") != len(imports):
                raise SystemExit(output + f"\nExpected every forbidden {name} dependency to be unresolved")
            print(f"{name}: rejected {len(imports)} imports from optional libraries", flush=True)
        finally:
            boundary.rename(root / fixture)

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
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--common", action="store_true", help="just the portable tests on the unpatched library")
    mode.add_argument("--preview", action="store_true", help="serve the ticket page locally until interrupted")
    parser.add_argument("--agent", type=Path, help="path to the OpenTelemetry Java agent 2.34.0 jar")
    parser.add_argument("--keep", type=Path)
    args = parser.parse_args()
    if args.preview:
        with tempfile.TemporaryDirectory() as tmp:
            runpy.run_path(str(here / "host.py"))["project"](Path(tmp))
            try:
                subprocess.run(["./kotlin", "run", "-m", "box-office-jvm"], cwd=tmp,
                               env={**os.environ, "TICKETS_PREVIEW": "1"}, check=True)
            except KeyboardInterrupt:
                pass
    elif args.keep:
        args.keep.mkdir(parents=True)
        check(args.keep.resolve(), args.common, args.agent)
    else:
        with tempfile.TemporaryDirectory() as tmp:
            check(Path(tmp), args.common, args.agent)
