"""Isolated test host adapted from the app-stack runner."""
from pathlib import Path
import os
import re
import shutil
import signal
import socket
import subprocess
import time
import urllib.error
import urllib.request

base = Path(__file__).resolve().parent
here = base / "modules"
repo = base.parents[1]
# The modules of the library that the prototype is built on, and the modules that the prototype adds.
library = ["http", "http-netty", "http-fetch", "http-jwt", "http-ksp", "kmp-jwt", "kmp-config/core", "kmp-config/http-config"]
prototype = ["observability", "http-engine", "http-app", "http-app-test", "http-otel", "http-micrometer", "invitations",
             "box-office-api", "box-office", "box-office-node", "box-office-jvm"]


def without(text, keys):
    """A module file without its top-level blocks of these keys: `plugins` needs the plugins of the root project."""
    kept, skipping = [], False
    for line in text.splitlines(keepends=True):
        if line[:1] not in (" ", "\t", "\n", ""):
            skipping = any(re.match(rf"{key}(@\w+)?:", line) for key in keys)
        if not skipping:
            kept.append(line)
    return "".join(kept)


def project(root, prepare=None):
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
    if prepare:
        prepare(root)
    # The OAuth client can send a call more than once. Its exchange, streaming and
    # authentication hooks differ from those of the original request-only client.
    sending = "class Call<" in (root / "http/src/Client.kt").read_text()
    client = "oauth.patch" if sending else "client.patch"
    for patch in [here / "library.patch", base / "scope.patch", base / client]:
        subprocess.run(["patch", "-p1", "-s", "-i", str(patch)], cwd=root, check=True)
    for engine in ["http-netty", "http-fetch"]:
        file = root / engine / "module.yaml"
        file.write_text(file.read_text().replace("../http: exported", "../http-engine: exported")
                        .replace("  - io.arrow-kt:arrow-fx-coroutines:2.3.0: exported\n", ""))
    for module in ["http", "http-netty", "http-fetch", "http-ksp", *prototype]:
        shutil.copytree(here / module, root / module, dirs_exist_ok=True)
    (root / "project.yaml").write_text("modules:\n" + "".join(f"  - {name}\n" for name in library + prototype))
    for patch in ["status.patch", "middleware.patch", "capture.patch"]:
        subprocess.run(["patch", "-p1", "-s", "-i", str(base / patch)], cwd=root, check=True)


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
