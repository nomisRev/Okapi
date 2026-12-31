"""Run a WASI HTTP fixture against one local host, preserving unittest selection."""
from argparse import ArgumentParser
from collections import deque
from contextlib import contextmanager
from dataclasses import dataclass
from http.client import HTTPResponse, RemoteDisconnected
import os
from pathlib import Path
import re
import signal
import subprocess
import sys
from threading import Thread, Timer
import unittest

ROOT = Path(__file__).resolve().parents[2]
WORK = ROOT / "build" / "wasi-http"
sys.path.insert(0, str(ROOT / "tools/wasi-package"))


@dataclass
class Host:
    component: str
    runtime: str = "wasmtime"
    prebuilt: bool = False
    strict_raw: bool = False

    def run_tests(self):
        parser = ArgumentParser(add_help=False, allow_abbrev=False)
        parser.add_argument("--runtime", choices=["wasmtime", "spin", "wash"], default=self.runtime)
        parser.add_argument("--prebuilt", action="store_true", help="use the existing .wasm file")
        if self.component == "tests":
            parser.add_argument("--strict-raw", action="store_true", help="require the original BytesContract results")
        _, args = parser.parse_known_args(namespace=self)
        if "-h" in args or "--help" in args:
            parser.print_help()
        unittest.main(argv=[sys.argv[0], *args])

    def prepare(self):
        self.artifact = WORK / f"{self.component}.wasm"
        if self.prebuilt:
            if not self.artifact.is_file() or not self.artifact.stat().st_size:
                raise FileNotFoundError(f"Missing or empty prebuilt WASI component: {self.artifact}")
        else:
            task = "packageWasiTests" if self.component == "tests" else "packageWasi"
            wrapper = ROOT / ("kotlin.bat" if sys.platform == "win32" else "kotlin")
            subprocess.run([wrapper, "do", task], cwd=ROOT, check=True)

        if self.runtime == "wash":
            import wash_host as driver
        elif self.runtime == "spin":
            import spin_host as driver
        else:
            import wasmtime_host as driver
        if self.prebuilt or self.runtime != "wasmtime":  # Both package tasks install Wasmtime.
            driver.prepare()
        self.driver = driver
        print(f"Testing {self.artifact.name} on {self.runtime}", flush=True)

    def serve(self, directory=None, **variables):
        return self.driver.serve(self.artifact, directory, **variables)

    @property
    def raw_differences(self):
        return {} if self.strict_raw else self.driver.RAW_DIFFERENCES


def loopback_hosts(variables):
    return [f"http://127.0.0.1:{int(variables[key])}"
            for key in ("SERVER_PORT", "UPSTREAM_PORT", "CLOSED_PORT", "JWKS_PORT") if key in variables]


def wait_for_port(server, ready, timeout, kill, *, listening=None):
    # Windows selectors cannot wait on a subprocess pipe. Killing a stalled
    # host releases readline even if it wrote only part of its first line.
    expired = False

    def abort():
        nonlocal expired
        expired = True
        kill()

    boot = deque(maxlen=20)
    port = None
    deadline = Timer(timeout, abort)
    deadline.start()
    try:
        while line := server.stdout.readline():
            boot.append(line)
            # Some hosts announce a bound socket before deploying the component.
            if port is None:
                match = re.search(listening or ready, line)
                if not match:
                    continue
                port = int(match[1])
                if listening:
                    continue
            if not listening or re.search(ready, line):
                break
    finally:
        deadline.cancel()
        deadline.join()
    if expired:
        raise TimeoutError(f"Host did not start in {timeout}s: {''.join(boot)}")
    if not line:
        raise RuntimeError(f"Host exited before serving HTTP: {''.join(boot)}")
    return port


@contextmanager
def run_host(args, ready, *, listening=None, cwd=None, timeout=60, process_group=False, env=None):
    """Own the host from startup through shutdown, including CLI child processes."""
    with subprocess.Popen(args, cwd=cwd, env=env, start_new_session=process_group,
                          stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          encoding="utf-8", errors="replace") as server:
        def stop(force=False):
            if process_group:
                # macOS can return EPERM for a group containing only zombies.
                # Reap its leader but still signal any surviving children.
                server.poll()
                try:
                    os.killpg(server.pid, signal.SIGKILL if force else signal.SIGTERM)
                except ProcessLookupError:
                    pass
                except PermissionError:
                    if server.poll() is None:
                        raise
            elif server.poll() is None:
                if force:
                    server.kill()
                else:
                    server.terminate()

        # Keep draining output while requests run so a full pipe cannot block the host.
        output = deque(maxlen=80)
        failures = []

        def drain():
            for line in server.stdout:
                output.append(line)
                if "worker failed" in line:
                    failures.append(line)

        reader = Thread(target=drain, daemon=True)
        try:
            port = wait_for_port(server, ready, timeout, lambda: stop(force=True), listening=listening)
            reader.start()
            yield port
            if server.poll() is not None:
                raise RuntimeError(f"{args[0]} exited during the test with status {server.returncode}")
        finally:
            stop()
            try:
                server.wait(timeout=10)
                if reader.ident is not None:
                    reader.join(timeout=10)
                    if reader.is_alive():
                        raise TimeoutError(f"{args[0]} kept its output open")
            except (subprocess.TimeoutExpired, TimeoutError):
                stop(force=True)
                server.wait()
                raise
            if failures:
                raise AssertionError("".join(failures) + "\nHost output:\n" + "".join(output))
            log = "".join(output).strip()
            if log and (sys.exc_info()[0] or re.search(r"warn|error", log, re.IGNORECASE)):
                print(log)


def raw_expectation(value):
    if value == "disconnected":
        return None
    if value.startswith("refused "):
        return int(value.split()[1]), None
    return 200, value


def raw_response(sock):
    # Keep EOF, a status and a successful response body distinct. A 200
    # containing the text "refused 400" must never satisfy a rejection.
    with HTTPResponse(sock) as response:
        try:
            response.begin()
        except RemoteDisconnected:
            return None
        return response.status, response.read().decode() if response.status == 200 else None
