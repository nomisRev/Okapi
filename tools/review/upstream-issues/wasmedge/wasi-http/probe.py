"""Time the demo on loopback, checking progress and payloads separately."""
from argparse import ArgumentParser
from contextlib import closing
from hashlib import sha256
from http.client import HTTPConnection, HTTPResponse
from http.server import ThreadingHTTPServer
from pathlib import Path
import sys
from time import monotonic

HOST = "127.0.0.1"
PREFIX = b"AbC"
BLOCK = bytes(range(256))


def upstream(port):
    # Use the same HTTP peer as the component demo, including its response framing.
    sys.path.insert(0, str(Path(__file__).resolve().parents[5] / "wasi/tests/hosts"))
    from test import Upstream

    with ThreadingHTTPServer((HOST, port), Upstream) as server:
        print(f"UPSTREAM_PORT={server.server_port}", flush=True)
        server.serve_forever()


def exchange(port, path, body=None, status=200):
    start = monotonic()
    streaming = path in ("/stream", "/duplex")
    with closing(HTTPConnection(HOST, port, timeout=180)) as client:
        if body is None:
            client.request("GET", path)
        else:
            headers = {"Content-Type": "application/octet-stream", "Content-Length": str(len(body))}
            client.request("POST", path, body[:len(PREFIX)] if streaming else body, headers)
        # getresponse() detaches the socket on Connection: close. A later
        # client.send() would then put the tail on a second connection.
        with HTTPResponse(client.sock) as response:
            response.begin()
            if response.status != status:
                elapsed = monotonic() - start
                raise AssertionError(f"{path} expected {status}, got {response.status} after {elapsed:.3f}s")
            prefix = b""
            if streaming:
                prefix = response.read(len(PREFIX))
                if prefix != (PREFIX.swapcase() if path == "/duplex" else PREFIX):
                    raise AssertionError(f"{path} unexpected first bytes {prefix!r}")
                print(f"{path} {len(body)} bytes, prefix in {monotonic() - start:.3f}s", flush=True)
                client.send(body[len(PREFIX):])
            data = prefix + response.read()
        print(f"{path} HTTP {status}, {len(data)} bytes in {monotonic() - start:.3f}s", flush=True)
        return data


def probe(port, case):
    if case in ("stream", "duplex"):
        for kib in (1, 16, 128):
            body = PREFIX + BLOCK * (4 * kib)
            data = exchange(port, "/" + case, body)
            if data != (body.swapcase() if case == "duplex" else body):
                raise AssertionError(f"{case} wrong payload for {kib} KiB tail")
    elif case == "relay":
        for kib in (1, 64):
            body = BLOCK * (4 * kib)
            if exchange(port, "/echo", body) != body:
                raise AssertionError(f"Wrong echo for {kib} KiB")
            if exchange(port, "/relay", body) != body[::-1]:
                raise AssertionError(f"Wrong relay for {kib} KiB")
    elif case == "sha256":
        body = BLOCK * 256
        if exchange(port, "/sha256", body) != sha256(body).digest():
            raise AssertionError("Wrong SHA-256 digest")
    elif case == "limit":
        if exchange(port, "/proxy?name=at-limit") != b"x" * 65536:
            raise AssertionError("Wrong 64 KiB response")
        exchange(port, "/proxy?name=over-limit", status=502)


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--upstream", type=int, help="serve the demo's upstream on this port")
    mode.add_argument("--port", type=int, help="probe the demo on this port")
    cases = ["stream", "duplex", "sha256", "limit", "relay"]
    parser.add_argument("--cases", choices=cases, nargs="+", default=cases)
    args = parser.parse_args()
    if args.upstream is not None:
        upstream(args.upstream)
    else:
        for case in args.cases:
            probe(args.port, case)
