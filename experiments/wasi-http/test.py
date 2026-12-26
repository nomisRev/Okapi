"""Run a freshly built component on a Wasmtime-assigned loopback port."""
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Event, Thread
from urllib.parse import parse_qs, urlsplit
import hashlib
import json
import re
import selectors
import subprocess
import time
import unittest

HERE = Path(__file__).resolve().parent
WORK = HERE.parents[1] / "build" / "wasi-http"


class Upstream(BaseHTTPRequestHandler):
    def chunks(self):
        if self.headers.get("Transfer-Encoding") == "chunked":
            while size := int(self.rfile.readline(), 16):
                yield self.rfile.read(size)
                self.rfile.read(2)
            self.rfile.readline()
        else:
            yield self.rfile.read(int(self.headers["Content-Length"]))

    def do_POST(self):
        if self.path == "/stream":
            self.protocol_version = "HTTP/1.1"
            self.send_response(200)
            self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()
            for data in self.chunks():
                # Transform each byte so a local echo can't satisfy the test.
                self.wfile.write(f"{len(data):x}\r\n".encode() + data.swapcase() + b"\r\n")
            self.wfile.write(b"0\r\n\r\n")
            return
        if self.path != "/echo":
            self.send_error(404)
            return
        data = b"".join(self.chunks())
        self.send_response(200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data[::-1])

    def do_GET(self):
        target = urlsplit(self.path)
        if target.path == "/events":
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.end_headers()
            self.wfile.write(b"event: tick\ndata: 42\n\n")
            # Keep the response open. Only the client can end this exchange.
            self.connection.settimeout(5)
            try:
                if self.connection.recv(1) == b"":
                    self.server.disconnected.set()
            except ConnectionResetError:
                self.server.disconnected.set()
            except TimeoutError:
                pass
            return
        name = parse_qs(target.query)["name"][0]
        if name == "timeout":
            time.sleep(3)
            return
        unknown = name in ("at-limit", "over-limit")
        if unknown:
            data = b"x" * (65536 if name == "at-limit" else 65537)
        else:
            data = bytes(65537) if name == "large" else (target.path + " " + name).encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        if not unknown:
            self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data[:2])
        time.sleep(0.03)
        self.wfile.write(data[2:])


class HttpComponent(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        subprocess.run([HERE / "build.sh"], check=True)
        upstream = ThreadingHTTPServer(("127.0.0.1", 0), Upstream)
        cls.disconnected = upstream.disconnected = Event()
        Thread(target=upstream.serve_forever, daemon=True).start()
        cls.addClassCleanup(upstream.server_close)
        cls.addClassCleanup(upstream.shutdown)
        runtime = WORK / "wasmtime"
        cls.tokens = json.loads(subprocess.check_output(["node", HERE / "tokens.mjs"]))
        server = subprocess.Popen(
            [runtime if runtime.exists() else "wasmtime", "serve", "--addr", "127.0.0.1:0",
             "--env", f"UPSTREAM_PORT={upstream.server_port}",
             "--env", "VERIFY_JWK=" + json.dumps(cls.tokens["jwk"]),
             # Force the component to split writes at a host permit smaller than a flow chunk.
             "-S", "cli,http-outgoing-body-chunk-size=1024,http-outgoing-body-buffer-chunks=1",
             "-W", "gc,exceptions,function-references", WORK / "server.wasm"],
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
        )
        cls.addClassCleanup(cls.stop, server)
        with selectors.DefaultSelector() as ready:
            ready.register(server.stdout, selectors.EVENT_READ)
            if not ready.select(30):
                raise TimeoutError("Wasmtime did not start")
            line = server.stdout.readline()
        match = re.search(r"Serving HTTP on http://127\.0\.0\.1:(\d+)", line)
        if not match:
            raise RuntimeError(line)
        cls.port = int(match[1])

    @staticmethod
    def stop(server):
        server.terminate()
        try:
            output, _ = server.communicate(timeout=10)
        except subprocess.TimeoutExpired:
            server.kill()
            server.wait()
            raise
        if "worker failed" in output:
            raise AssertionError(output)
        if output.strip() == "error: hyper::Error(IncompleteMessage)":
            print("Wasmtime reported the early SSE disconnect:", output.strip())
        elif output:
            print(output)

    def call(self, method, target, status, body=None, media_type="application/octet-stream"):
        client = HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            headers = {} if body is None else {"Content-Type": media_type}
            client.request(method, target, body, headers, encode_chunked=body is not None and not isinstance(body, bytes))
            response = client.getresponse()
            self.assertEqual(response.status, status)
            return response.headers, response.read()
        finally:
            client.close()

    def test_sha256(self):
        data = bytes(range(256)) * 256
        self.assertEqual(self.call("POST", "/sha256", 200, data)[1], hashlib.sha256(data).digest())

    def test_jwt(self):
        for case in ["valid", "otherKey", "expired", "otherAudience", "otherIssuer", "changedPayload"]:
            with self.subTest(case=case):
                result = self.call("POST", "/verify", 200, self.tokens[case].encode(), "text/plain")[1]
                self.assertEqual(result, b"valid" if case == "valid" else b"invalid")

    def test_cancellation_releases_the_longer_timer(self):
        start = time.monotonic()
        self.assertEqual(self.call("GET", "/slow", 200)[1], b"resumed")
        self.assertLess(time.monotonic() - start, 4)

    def test_outgoing_request(self):
        self.assertEqual(self.call("GET", "/proxy?name=a%26b", 200)[1], b"/hello a&b")
        self.call("GET", "/proxy?name=large", 502)
        self.call("GET", "/proxy?name=timeout", 504)

    def test_outgoing_body(self):
        data = bytes(range(256)) * 256
        self.assertEqual(self.call("POST", "/relay", 200, data)[1], data[::-1])

    def test_outgoing_limit_without_content_length(self):
        self.assertEqual(self.call("GET", "/proxy?name=at-limit", 200)[1], b"x" * 65536)
        self.call("GET", "/proxy?name=over-limit", 502)

    def test_outgoing_sse_stops_after_first_event(self):
        self.assertEqual(self.call("GET", "/first", 200)[1], b"42")
        self.assertTrue(self.disconnected.wait(3), "the upstream SSE stream stayed open")

    def test_event_subscriber_disconnects(self):
        client = HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            client.request("GET", "/events")
            with client.getresponse() as response:
                self.assertEqual(response.readline(), b"event: tick\n")
        finally:
            client.close()
        time.sleep(0.5)
        self.assertEqual(self.call("GET", "/hello?name=Ada", 200)[1], b"Hello, Ada!")

    def test_stream_round_trip_starts_before_upload_finishes(self):
        self.round_trip("/stream", lambda data: data)

    def test_wasi_client_reads_response_while_uploading(self):
        self.round_trip("/duplex", bytes.swapcase)

    def round_trip(self, path, transform):
        client = HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            data = b"AbC" + bytes(range(256)) * 512
            client.putrequest("POST", path)
            client.putheader("Content-Type", "application/octet-stream")
            client.putheader("Content-Length", str(len(data)))
            client.endheaders()
            client.send(data[:3])
            response = client.getresponse()
            self.assertEqual(response.status, 200)
            self.assertEqual(response.read(3), transform(data[:3]))
            client.send(data[3:])
            self.assertEqual(response.read(), transform(data[3:]))
        finally:
            client.close()

    def test_first_event_arrives_before_the_second(self):
        client = HTTPConnection("127.0.0.1", self.port, timeout=5)
        try:
            client.request("GET", "/events")
            response = client.getresponse()
            self.assertEqual(response.headers.get_content_type(), "text/event-stream")
            self.assertEqual(response.readline(), b"event: tick\n")
            self.assertEqual(response.readline(), b"data: 1\n")
            self.assertEqual(response.readline(), b"\n")
            first = time.monotonic()
            self.assertEqual(response.read(), b"event: tick\ndata: 2\n\n")
            self.assertGreater(time.monotonic() - first, 0.15)
        finally:
            client.close()

    def test_query_and_utf8_response(self):
        headers, body = self.call("GET", "/hello?name=Ren%C3%A9+%26+Ada", 200)
        self.assertEqual(headers.get_content_type(), "text/plain")
        self.assertEqual(body.decode(), "Hello, René & Ada!")

    def test_unframed_get_has_no_body(self):
        self.call("GET", "/empty", 204)
        self.call("GET", "/empty", 400, b"data")

    def test_head(self):
        headers, body = self.call("HEAD", "/hello?name=Ada", 200)
        self.assertEqual(headers.get_content_type(), "text/plain")
        self.assertEqual(body, b"")

    def test_routing(self):
        self.call("GET", "/hello", 400)
        self.call("GET", "/hello?name=%zz", 400)
        self.call("GET", "/missing", 404)
        headers, _ = self.call("GET", "/echo", 405)
        self.assertEqual(headers["Allow"], "POST")

    def test_echo_requires_a_body(self):
        _, body = self.call("POST", "/echo", 400, b"")
        self.assertIn(b"missing", body)

    def test_binary_around_write_and_body_limits(self):
        for size in [1, 1024, 1025, 16384, 16385, 65536]:
            with self.subTest(size=size):
                data = (bytes(range(256)) * 256)[:size]
                headers, result = self.call("POST", "/echo", 200, data)
                self.assertEqual(headers.get_content_type(), "application/octet-stream")
                self.assertEqual(result, data)

    def test_delayed_chunks(self):
        def parts():
            yield b"abc"
            time.sleep(0.05)
            yield b"\x00\xff"
        self.assertEqual(self.call("POST", "/echo", 200, parts())[1], b"abc\x00\xff")

    def test_over_limit_with_and_without_length(self):
        data = bytes(65536)
        self.call("POST", "/echo", 413, data + b"x")
        self.call("POST", "/echo", 413, iter([data, b"x"]))


if __name__ == "__main__":
    unittest.main()
