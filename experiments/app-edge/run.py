"""Run from any directory with Python 3, patch, lsof and the project's Kotlin toolchain."""
from pathlib import Path
import os
import shutil
import signal
import socket
import subprocess
import tempfile
import time
import urllib.request

here = Path(__file__).resolve().parent
repo = here.parents[1]
modules = ["example", "http", "http-checker", "http-engine-tests", "http-fetch", "http-fetch-live", "http-jwt", "http-ksp", "http-netty"]


def call(port, method, path, headers=None):
    request = urllib.request.Request(f"http://localhost:{port}{path}", method=method, headers=headers or {})
    with urllib.request.urlopen(request, timeout=10) as response:
        return response.status, response.read().decode()


def in_order(text, lines):
    at = -1
    for line in lines:
        at = text.find(line, at + 1)
        if at < 0:
            raise SystemExit(text + f"\nExpected, in this order: {line}")


with tempfile.TemporaryDirectory(prefix="typed-http-app-edge-") as directory:
    root = Path(directory)
    shutil.copy2(repo / "kotlin", root)
    for name in modules:
        shutil.copytree(repo / name, root / name, ignore=shutil.ignore_patterns("build", ".kotlin"))
    (root / "project.yaml").write_text("modules: [" + ", ".join(modules) + "]\n")
    subprocess.run(["patch", "-p1", "-i", str(here / "client.diff")], cwd=root, check=True)
    shutil.rmtree(root / "example/test")
    shutil.copy2(here / "probe.yaml", root / "example/module.yaml")
    for name in ("Calls.kt", "Tracing.kt", "App.kt", "Inference.kt"):
        shutil.copy2(here / name, root / "example/src")
    subprocess.run(["./kotlin", "build", "-m", "example", "-p", "jvm"], cwd=root, check=True, stdout=subprocess.DEVNULL)

    with socket.socket() as free:
        free.bind(("localhost", 0))
        port = free.getsockname()[1]
    log = root / "run.log"
    with open(log, "w") as out:
        app = subprocess.Popen(["./kotlin", "run", "-m", "example"], cwd=root, stdout=out, stderr=subprocess.STDOUT,
                               env={**os.environ, "PORT": str(port)})
    try:
        for _ in range(120):
            if f"listening on {port}" in log.read_text():
                break
            time.sleep(1)
        else:
            raise SystemExit(log.read_text() + "\nThe server did not start.")
        assert call(port, "POST", "/users/2/shout") == (200, '{"id":2,"name":"GRACE"}')
        assert call(port, "DELETE", "/users/3", {"Authorization": "Bearer anything"})[0] == 204
        assert call(port, "GET", "/health") == (200, "up")
        # The signal is for the JVM, which the toolchain started: it is the process that listens.
        jvm = int(subprocess.run(["lsof", "-ti", f"tcp:{port}", "-sTCP:LISTEN"], stdout=subprocess.PIPE, text=True, check=True).stdout.split()[0])
        os.kill(jvm, signal.SIGTERM)
        app.wait(timeout=60)
    finally:
        if app.poll() is None:
            app.kill()

    said = log.read_text()
    said = said[said.index(f"listening on {port}"):]
    print(said)
    in_order(said, [
        "users' API: GET /users/2 traceparent=00-", "span CLIENT 'GET'",
        "users' API: PATCH /users/2 traceparent=00-", "span CLIENT 'PATCH'",
        "span INTERNAL 'shout'", "span SERVER 'POST /users/{id}/shout'",
        "span CLIENT 'DELETE'", "span SERVER 'DELETE /users/{id}'",
        "1. told to stop", "2. drained", "3. the server has stopped", "4. the clients are closed", "5. telemetry is closed",
    ])
    if "'GET /health'" in said:
        raise SystemExit("The route outside `around` was traced.")

    wrong = here / "Wrong.kt"
    shutil.copy2(wrong, root / "example/src")
    result = subprocess.run(["./kotlin", "build", "-m", "example", "-p", "jvm"], cwd=root,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    lines = wrong.read_text().splitlines()
    for number, line in enumerate(lines, 1):
        reported = f"Wrong.kt:{number}:" in result.stdout
        before = lines[number - 2] if number > 1 else ""
        if before.startswith("// refused") and not reported:
            raise SystemExit(result.stdout + f"\nExpected a compile error for {line}")
        if before.startswith("// accepted") and reported:
            raise SystemExit(result.stdout + f"\nExpected no compile error for {line}")
    print("The compiler refused the five wrong uses, and accepted the stream without its block.")
