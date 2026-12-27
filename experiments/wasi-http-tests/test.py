"""Run the shared Kotlin contracts between two real WASI HTTP hosts."""
from http.client import HTTPConnection
import json
from pathlib import Path
import socket
import sys
from tempfile import TemporaryDirectory
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "wasi-http"))
from runtime_host import Host, raw_expectation, raw_response

host = Host("tests")
LOOPBACK = "127.0.0.1"


def describe(answer):
    if answer is None:
        return "disconnected"
    status, body = answer
    return f"HTTP {status}" if body is None else f"HTTP {status} {body!r}"


def get(port):
    client = HTTPConnection(LOOPBACK, port, timeout=60)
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
        host.prepare()
        with host.serve() as port:
            cls.cases = json.loads(get(port))

    def test_contracts(self):
        self.assertTrue(self.cases["tests"])
        for name in self.cases["tests"]:
            with self.subTest(case=name), TemporaryDirectory() as shared, socket.socket() as closed:
                # Reserve a port without listening for the connection failure case.
                closed.bind((LOOPBACK, 0))
                with host.serve(shared, CONTRACT=name) as server, host.serve(
                    shared, CONTRACT=name, SERVER_PORT=server, CLOSED_PORT=closed.getsockname()[1]
                ) as client:
                    # A 413 can race the remaining chunks of an upload.
                    for _ in range(10 if name == "limit" else 1):
                        self.assertEqual(get(client), f"passed {name}")
                    print(f"passed {name}", flush=True)

    def test_refusal_does_not_wait_for_upload_to_finish(self):
        with host.serve(CONTRACT="limit") as server:
            client = HTTPConnection(LOOPBACK, server, timeout=5)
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
        differences = host.raw_differences
        self.assertTrue(self.cases["bytes"])
        self.assertFalse(differences.keys() - self.cases["bytes"].keys())
        with host.serve(CONTRACT="bytes") as server:
            for name, (wire, expected) in self.cases["bytes"].items():
                with self.subTest(case=name), socket.create_connection((LOOPBACK, server), timeout=10) as sock:
                    sock.sendall(wire.encode("latin-1"))
                    answer = raw_response(sock)
                    portable = raw_expectation(expected)
                    if answer != portable:
                        print(f"{host.runtime} raw difference {name!r}: "
                              f"expected {describe(portable)}, observed {describe(answer)}")
                    self.assertEqual(raw_expectation(differences.get(name, expected)), answer)
        print(f"checked {len(self.cases['bytes'])} raw requests", flush=True)


if __name__ == "__main__":
    host.run_tests()
