"""Run the shared Kotlin contracts between two real Wasmtime HTTP hosts."""
from contextlib import contextmanager
from http.client import HTTPConnection, HTTPResponse
import json
from pathlib import Path
import socket
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "wasi-http"))
from wasmtime_host import RUNTIME, WORK, prepare, run_tests, serving_port

HOST = "127.0.0.1"


@contextmanager
def serve(directory=None, **variables):
    args = [RUNTIME, "serve", "--addr", f"{HOST}:0",
            "-S", "cli", "-W", "gc,exceptions,function-references"]
    if directory:
        args.extend(["--dir", f"{directory}::/contract"])
    for key, value in variables.items():
        args.extend(["--env", f"{key}={value}"])
    with subprocess.Popen([*args, WORK / "tests.wasm"], stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, encoding="utf-8") as server:
        try:
            yield serving_port(server)
        finally:
            if server.poll() is None:
                server.terminate()
            try:
                output, _ = server.communicate(timeout=10)
            except subprocess.TimeoutExpired:
                server.kill()
                raise
            if "worker failed" in output:
                raise AssertionError(output)
            if output:
                print(output.strip())


def get(port):
    client = HTTPConnection(HOST, port, timeout=60)
    try:
        client.request("GET", "/")
        with client.getresponse() as response:
            result = response.read().decode()
            if response.status != 200:
                raise AssertionError(f"{response.status} {result}")
            return result
    finally:
        client.close()


class SharedContracts(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        prepare("tests")
        with serve() as port:
            cls.cases = json.loads(get(port))

    def test_contracts(self):
        self.assertTrue(self.cases["tests"])
        for name in self.cases["tests"]:
            with self.subTest(case=name), TemporaryDirectory() as shared, socket.socket() as closed:
                # Reserve a port without listening for the connection failure case.
                closed.bind((HOST, 0))
                with serve(shared, CONTRACT=name) as server, serve(
                    shared, CONTRACT=name, SERVER_PORT=server, CLOSED_PORT=closed.getsockname()[1]
                ) as client:
                    # A 413 can race the remaining chunks of an upload.
                    for _ in range(10 if name == "limit" else 1):
                        self.assertEqual(get(client), f"passed {name}")
                    print(f"passed {name}", flush=True)

    def test_refusal_does_not_wait_for_upload_to_finish(self):
        with serve(CONTRACT="limit") as server:
            client = HTTPConnection(HOST, server, timeout=5)
            try:
                client.putrequest("POST", "/users/import")
                client.putheader("Content-Type", "application/json")
                client.putheader("Transfer-Encoding", "chunked")
                client.endheaders()
                # Exceed the endpoint's 1 KiB limit and withhold the terminating chunk.
                client.send(b"800\r\n" + b" " * 2048 + b"\r\n")
                with client.getresponse() as response:
                    self.assertEqual(response.status, 413)
                    response.read()
            finally:
                client.close()

    def test_raw_http(self):
        # Wasmtime's parser strips fragments and rejects these two inputs
        # before invoking the component. Keep the shared expectations intact.
        differences = {
            "a fragment": "[a] ? http://x.example",
            "a quote and braces": "refused 400",
            "an escaped host": "refused 400",
        }
        self.assertTrue(self.cases["bytes"])
        self.assertFalse(differences.keys() - self.cases["bytes"].keys())
        with serve(CONTRACT="bytes") as server:
            for name, (wire, expected) in self.cases["bytes"].items():
                with self.subTest(case=name), socket.create_connection((HOST, server), timeout=10) as sock:
                    sock.sendall(wire.encode("latin-1"))
                    with HTTPResponse(sock) as response:
                        response.begin()
                        answer = response.read().decode() if response.status == 200 else f"refused {response.status}"
                        self.assertEqual(differences.get(name, expected), answer)
        print(f"checked {len(self.cases['bytes'])} raw requests", flush=True)


if __name__ == "__main__":
    run_tests()
