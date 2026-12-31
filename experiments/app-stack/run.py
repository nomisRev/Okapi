"""Builds the prototype on a copy of this tree, and checks what the README says of it.

Run from any directory with Python 3, `patch`, `lsof` and the project's Kotlin toolchain:

    python3 experiments/app-stack/run.py                 # the tests, the cost and two programs on Netty
    python3 experiments/app-stack/run.py --keep <dir>    # the same, and the project stays in <dir> to be read and run
    python3 experiments/app-stack/run.py --agent <jar>   # and the invitations under OpenTelemetry's Java agent
"""
from pathlib import Path
import argparse
import os
import re
import shutil
import signal
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.request

here = Path(__file__).resolve().parent
repo = here.parents[1]
# The modules of the library that the prototype is built on, and the modules that the prototype adds.
library = ["http", "http-netty", "http-jwt", "http-ksp", "kmp-jwt", "kmp-config/core", "kmp-config/http-config"]
prototype = ["edge", "http-otel", "http-micrometer", "hello", "invitations", "complex", "cost"]


def without(text, keys):
    """A module file without its top-level blocks of these keys: `plugins` needs the plugins of the root project."""
    kept, skipping = [], False
    for line in text.splitlines(keepends=True):
        if line[:1] not in (" ", "\t", "\n", ""):
            skipping = any(re.match(rf"{key}(@\w+)?:", line) for key in keys)
        if not skipping:
            kept.append(line)
    return "".join(kept)


def project(root):
    shutil.copy2(repo / "kotlin", root)
    for name in library:
        shutil.copytree(repo / name, root / name, ignore=shutil.ignore_patterns("build", ".kotlin"))
        file = root / name / "module.yaml"
        # Only the tests of `http` run here. The tests of the others need modules that are not copied.
        if name == "http":
            file.write_text(without(file.read_text(), ["plugins"]))
        else:
            file.write_text(without(file.read_text(), ["plugins", "test-dependencies"]))
            for tests in (root / name).glob("test*"):
                shutil.rmtree(tests)
    patched = subprocess.run(["patch", "-p1", "-s", "-i", str(here / "library.patch")], cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if patched.returncode != 0:
        raise SystemExit(patched.stdout + "\nlibrary.patch does not apply: it was made on commit c6af7a6, and `http` or `http-netty` changed since.")
    shutil.copytree(here / "project", root, dirs_exist_ok=True)
    (root / "project.yaml").write_text("modules:\n" + "".join(f"  - {name}\n" for name in library + prototype))


def kotlin(root, *arguments):
    result = subprocess.run(["./kotlin", *arguments], cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if result.returncode != 0:
        raise SystemExit(result.stdout + f"\n./kotlin {' '.join(arguments)} failed.")
    return result.stdout


def tests(root, module, *arguments, said=()):
    out = kotlin(root, "test", "-m", module, *arguments)
    for line in out.splitlines():
        if line.startswith(said):
            print("  " + line)
    passed = re.search(r"\[\s*(\d+) tests successful", out)
    print(f"{module}: {passed.group(1) if passed else '?'} tests pass")


def free():
    with socket.socket() as probe:
        probe.bind(("localhost", 0))
        return probe.getsockname()[1]


def call(port, path, headers=None):
    request = urllib.request.Request(f"http://localhost:{port}{path}", headers=headers or {})
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return response.status, response.read().decode()
    except urllib.error.HTTPError as refused:
        return refused.code, refused.read().decode()


def in_order(text, lines):
    at = -1
    for line in lines:
        at = text.find(line, at + 1)
        if at < 0:
            raise SystemExit(text + f"\nExpected, in this order: {line}")


def program(root, module, port, environment, calls, arguments=(), wait=0.0):
    """Starts a program, calls it, sends `SIGTERM` to its JVM, and gives back what it wrote."""
    log = root / f"{module}.log"
    with open(log, "w") as out:
        app = subprocess.Popen(["./kotlin", "run", "-m", module, *arguments], cwd=root, stdout=out, stderr=subprocess.STDOUT,
                               env={**os.environ, "PORT": str(port), **environment})
    try:
        for _ in range(240):
            if f"listening on {port}" in log.read_text():
                break
            if app.poll() is not None:
                raise SystemExit(log.read_text() + f"\n{module} ended before it listened.")
            time.sleep(0.5)
        else:
            raise SystemExit(log.read_text() + f"\n{module} did not start.")
        calls()
        time.sleep(wait)
        # The signal is for the JVM, which the toolchain started: it is the process that listens.
        jvm = int(subprocess.run(["lsof", "-ti", f"tcp:{port}", "-sTCP:LISTEN"], stdout=subprocess.PIPE, text=True, check=True).stdout.split()[0])
        os.kill(jvm, signal.SIGTERM)
        app.wait(timeout=60)
    finally:
        if app.poll() is None:
            app.kill()
    return log.read_text()


def check(root, agent):
    print("building `http` for every platform, with the patch and Telemetry.kt")
    kotlin(root, "build", "-m", "http")
    tests(root, "http", "-p", "jvm")
    tests(root, "invitations", said=("LIFE", "SCOPE"))
    tests(root, "complex", said=("READY",))
    for line in kotlin(root, "run", "-m", "cost", "--jvm-args=-Dkotlinx.coroutines.debug=off").splitlines():
        if line.startswith("COST"):
            print("  " + line)

    # The smallest application: one endpoint, no settings.
    port = free()

    def hello():
        assert call(port, "/hello") == (200, "Hello"), call(port, "/hello")
        assert call(port, "/nothing")[0] == 404

    said = program(root, "hello", port, {}, hello)
    in_order(said, [f"listening on {port}", "the server has stopped: no request is running", "the jobs have ended"])
    print("hello: answered, and ended in order")

    # Two features, a pool, a second port for the probes and the metrics.
    port, admin = free(), free()
    settings = {
        "ADMIN_PORT": str(admin), "DATABASE_URL": "jdbc:h2:mem:complex;DB_CLOSE_DELAY=-1", "DATABASE_USER": "sa", "DATABASE_PASSWORD": "secret",
        "DIRECTORY_URL": "https://directory.example.com", "DIRECTORY_TOKEN_URL": "https://id.example.com",
        "DIRECTORY_CLIENT_ID": "me", "DIRECTORY_CLIENT_SECRET": "secret", "NOTIFICATIONS_BROKER_URL": "mem://",
    }

    def complex():
        assert call(admin, "/health/ready") == (200, '{"serving":true,"database":true,"broker":true}'), call(admin, "/health/ready")
        assert call(port, "/notifications/last") == (200, "none")
        assert call(port, "/health/ready")[0] == 404, "the probes are on the admin port alone"
        metrics = call(admin, "/metrics")[1]
        assert 'uri="/notifications/last"' in metrics and 'uri="NOT_FOUND"' in metrics, metrics
        assert "health" not in metrics, "a probe on the admin port was measured"

    said = program(root, "complex", port, settings, complex)
    in_order(said, [f"listening on {port}", "the server has stopped: no request is running", "the jobs have ended", "Shutdown completed"])
    print("complex: probes and metrics on the admin port, which is not measured, and ended in order")

    if agent:
        port = free()
        settings = {
            "DATABASE_URL": "jdbc:h2:mem:app;DB_CLOSE_DELAY=-1", "DATABASE_USER": "sa", "DATABASE_PASSWORD": "secret",
            "TOKENS_ISSUER": "https://id.example.com", "TOKENS_AUDIENCE": "invitations",
            "OTEL_JAVAAGENT": "1", "OTEL_SERVICE_NAME": "invitations", "OTEL_TRACES_EXPORTER": "console",
            "OTEL_METRICS_EXPORTER": "none", "OTEL_LOGS_EXPORTER": "none", "OTEL_BSP_SCHEDULE_DELAY": "200",
        }
        trace = "0af7651916cd43dd8448eb211c80319c"

        def traced():
            assert call(port, "/invitations/1", {"traceparent": f"00-{trace}-b7ad6b7169203331-01"})[0] == 404

        said = program(root, "invitations", port, settings, traced, arguments=[f"--jvm-args=-javaagent:{Path(agent).resolve()}"], wait=2.0)
        servers = [line for line in said.splitlines() if trace in line and " SERVER " in line]
        assert len(servers) == 1, servers
        assert "'GET /invitations/{id}'" in servers[0] and "io.opentelemetry.netty-4.1" in servers[0], servers[0]
        assert any(trace in line and "'SELECT" in line for line in said.splitlines()), "the statement of JDBC is not in the trace of its request"
        print("under the agent: one SERVER span, the agent's, with our route, and the statement of JDBC in its trace")


parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
parser.add_argument("--keep", metavar="DIR", help="make the project in this directory, which must not exist, and leave it there")
parser.add_argument("--agent", metavar="JAR", help="opentelemetry-javaagent.jar, version 2.34.0")
options = parser.parse_args()

if options.keep:
    kept = Path(options.keep).resolve()
    kept.mkdir(parents=True)
    project(kept)
    check(kept, options.agent)
    print(f"The project is in {kept}")
else:
    with tempfile.TemporaryDirectory(prefix="typed-http-app-stack-") as directory:
        project(Path(directory))
        check(Path(directory), options.agent)
