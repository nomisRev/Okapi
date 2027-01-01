"""Run a local or prebuilt component on a host-assigned loopback port."""
from contextlib import ExitStack, contextmanager
from http.client import HTTPConnection, HTTPResponse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Event, Thread
from urllib.parse import parse_qs, urlsplit
import hashlib
import json
import subprocess
import time
import unittest

from runtime_host import Host

HERE = Path(__file__).resolve().parent
host = Host("server")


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
        host.prepare()
        upstream = ThreadingHTTPServer(("127.0.0.1", 0), Upstream)
        cls.disconnected = upstream.disconnected = Event()
        Thread(target=upstream.serve_forever, daemon=True).start()
        cls.addClassCleanup(upstream.server_close)
        cls.addClassCleanup(upstream.shutdown)
        cls.tokens = json.loads(subprocess.check_output(["node", HERE / "tokens.mjs"]))
        stack = ExitStack()
        cls.addClassCleanup(stack.close)
        cls.port = stack.enter_context(host.serve(
            UPSTREAM_PORT=upstream.server_port, VERIFY_JWK=json.dumps(cls.tokens["jwk"])
        ))

    def call(self, method, target, status, body=None, media_type="application/octet-stream", *,
             authorization=None, port=None):
        client = HTTPConnection("127.0.0.1", port or self.port, timeout=10)
        try:
            headers = {} if body is None else {"Content-Type": media_type}
            if authorization is not None:
                headers["Authorization"] = authorization
            client.request(method, target, body, headers, encode_chunked=body is not None and not isinstance(body, bytes))
            response = client.getresponse()
            self.assertEqual(response.status, status)
            return response.headers, response.read()
        finally:
            client.close()

    def test_sha256(self):
        data = bytes(range(256)) * 256
        self.assertEqual(self.call("POST", "/sha256", 200, data)[1], hashlib.sha256(data).digest())

    def test_crypto_contract(self):
        self.assertEqual(self.call("GET", "/check-crypto", 200)[1], b"ok")

    def test_jwt(self):
        for case in ["valid", "otherKey", "expired", "otherAudience", "otherIssuer", "changedPayload"]:
            with self.subTest(case=case):
                result = self.call("POST", "/verify", 200, self.tokens[case].encode(), "text/plain")[1]
                self.assertEqual(result, b"valid" if case == "valid" else b"invalid")

    def test_rs256(self):
        tokens = json.loads(subprocess.check_output(["node", HERE / "tokens.mjs", "RS256", "3072"]))
        with host.serve(VERIFY_JWK=json.dumps(dict(tokens["jwk"], alg="RS256"))) as port:
            for case in ["valid", "otherKey", "changedPayload", "otherAudience", "expired"]:
                with self.subTest(case=case):
                    result = self.call("POST", "/verify", 200, tokens[case].encode(), "text/plain", port=port)[1]
                    self.assertEqual(result, b"valid" if case == "valid" else b"invalid")
            for case, status in [("valid", 200), ("otherScope", 403), ("embeddedKey", 401), ("otherAlgorithm", 401)]:
                with self.subTest(case=case):
                    _, body = self.call("GET", "/me", status, port=port, authorization="Bearer " + tokens["access"][case])
                    self.assertEqual(body, b"ada" if status == 200 else b"")
            # Each host has exactly one configured algorithm.
            self.call("GET", "/me", 401, port=port, authorization="Bearer " + self.tokens["access"]["valid"])
            self.call("GET", "/me", 401, authorization="Bearer " + tokens["access"]["valid"])

    def test_bearer_subject(self):
        for case, scheme, subject in [("valid", "Bearer", b"ada"), ("anotherSubject", "bearer", b"bob")]:
            with self.subTest(case=case):
                headers, body = self.call("GET", "/me", 200, authorization=scheme + " " + self.tokens["access"][case])
                self.assertIn("Content-Type", headers)
                self.assertEqual(headers.get_content_type(), "text/plain")
                self.assertNotIn("WWW-Authenticate", headers)
                self.assertEqual(body, subject)

    def test_bearer_credentials(self):
        for authorization in [None, "Basic YTpi"]:
            with self.subTest(authorization=authorization):
                headers, body = self.call("GET", "/me", 401, authorization=authorization)
                self.assertEqual(headers.get_all("WWW-Authenticate"), ["Bearer"])
                self.assertEqual(body, b"")
        headers, _ = self.call("GET", "/me", 400, authorization="Bearer")
        self.assertEqual(headers.get_all("WWW-Authenticate"), ['Bearer error="invalid_request"'])

    def test_bearer_invalid_token(self):
        tokens = {**self.tokens["access"], "malformed": "not-a-jwt"}
        for case in ["malformed", "otherKey", "changedPayload", "expired", "missingExpiry", "otherAudience", "otherIssuer",
                     "missingType", "otherType", "otherAlgorithm", "embeddedKey", "missingSubject", "emptySubject",
                     "numericSubject", "nullSubject", "numericScope", "nullScope"]:
            with self.subTest(case=case):
                headers, body = self.call("GET", "/me", 401, authorization="Bearer " + tokens[case])
                self.assertEqual(headers.get_all("WWW-Authenticate"), ['Bearer error="invalid_token"'])
                self.assertEqual(body, b"")

    def test_bearer_insufficient_scope(self):
        for case in ["missingScope", "otherScope"]:
            with self.subTest(case=case):
                headers, body = self.call("GET", "/me", 403, authorization="Bearer " + self.tokens["access"][case])
                self.assertEqual(headers.get_all("WWW-Authenticate"),
                                 ['Bearer error="insufficient_scope", scope="profile"'])
                self.assertEqual(body, b"")

    def test_bearer_unavailable_key(self):
        # 32 zero bytes in base64url. Both coordinates have the right shape but (0, 0) isn't on P-256.
        off_curve = dict(self.tokens["jwk"], x="A" * 43, y="A" * 43)
        for config in [{}, {"VERIFY_JWK": "not-json"}, {"VERIFY_JWK": json.dumps(off_curve)}]:
            with self.subTest(config=config), host.serve(**config) as port:
                headers, body = self.call("GET", "/me", 503, port=port,
                                          authorization="Bearer " + self.tokens["access"]["valid"])
                self.assertNotIn("WWW-Authenticate", headers)
                self.assertEqual(body, b"")

    @contextmanager
    def jwks_host(self, status, document, media_type="application/jwk-set+json", *, local_key=False):
        requests = []
        finished = Event()

        class Issuer(BaseHTTPRequestHandler):
            def do_GET(self):
                requests.append((self.path, "Authorization" in self.headers, self.headers.get_all("Accept", [])))
                if self.path != "/jwks.json":
                    self.send_error(404)
                    return
                if document is None:
                    # Leave the response pending until the client has timed out.
                    finished.wait(5)
                    return
                self.send_response(status)
                self.send_header("Content-Type", media_type)
                self.send_header("Content-Length", str(len(document)))
                self.end_headers()
                self.wfile.write(document)

        # A fresh host per document keeps failures independent of previously fetched keys.
        config = {"VERIFY_JWK": json.dumps(self.tokens["jwk"])} if local_key else {}
        with ThreadingHTTPServer(("127.0.0.1", 0), Issuer) as issuer:
            Thread(target=issuer.serve_forever, daemon=True).start()
            try:
                with host.serve(JWKS_PORT=issuer.server_port, **config) as port:
                    yield port, requests
            finally:
                finished.set()
                issuer.shutdown()
        self.assertTrue(requests, "the component never contacted the issuer")
        for path, authorized, accept in requests:
            self.assertEqual(path, "/jwks.json")
            self.assertFalse(authorized, "the caller's credentials reached the issuer")
            self.assertEqual({value.strip() for header in accept for value in header.split(",")},
                             {"application/json", "application/jwk-set+json"})

    def test_jwks(self):
        tokens = json.loads(subprocess.check_output(["node", HERE / "jwks.mjs"]))
        self.assertCountEqual([key["kid"] for key in tokens["keys"]], ["ec", "rsa"])
        document = json.dumps({"keys": tokens["keys"]}).encode()
        with self.jwks_host(200, document, local_key=True) as (port, requests):
            headers, _ = self.call("GET", "/me/jwks", 401, port=port)
            self.assertEqual(headers.get_all("WWW-Authenticate"), ["Bearer"])
            headers, _ = self.call("GET", "/me/jwks", 401, port=port,
                                   authorization="Bearer " + self.tokens["access"]["otherAlgorithm"])
            self.assertEqual(headers.get_all("WWW-Authenticate"), ['Bearer error="invalid_token"'])
            self.assertFalse(requests, "the route fetched keys before accepting a token algorithm")
            for case, subject in [("ES256", b"ada"), ("RS256", b"bob")]:
                with self.subTest(case=case):
                    headers, body = self.call("GET", "/me/jwks", 200, port=port, authorization="Bearer " + tokens[case])
                    self.assertNotIn("WWW-Authenticate", headers)
                    self.assertEqual(body, subject)
            # A token valid for /me must not bypass the issuer's key set.
            tokens["localKey"] = self.tokens["access"]["valid"]
            for case in ["unknownKid", "wrongKid", "otherIssuer", "otherAudience", "localKey"]:
                with self.subTest(case=case):
                    headers, body = self.call("GET", "/me/jwks", 401, port=port, authorization="Bearer " + tokens[case])
                    self.assertEqual(headers.get_all("WWW-Authenticate"), ['Bearer error="invalid_token"'])
                    self.assertEqual(body, b"")
            headers, body = self.call("GET", "/me/jwks", 403, port=port, authorization="Bearer " + tokens["otherScope"])
            self.assertEqual(headers.get_all("WWW-Authenticate"), ['Bearer error="insufficient_scope", scope="profile"'])
            self.assertEqual(body, b"")

    def test_jwks_unavailable(self):
        def unavailable(port):
            headers, body = self.call("GET", "/me/jwks", 503, port=port,
                                      authorization="Bearer " + self.tokens["access"]["valid"])
            self.assertNotIn("WWW-Authenticate", headers)
            self.assertEqual(body, b"")

        unavailable(self.port)  # VERIFY_JWK is present but JWKS_PORT is absent.
        for case, status, document in [("unavailable", 503, b""), ("malformed", 200, b'{"keys":'), ("timeout", 200, None)]:
            with self.subTest(case=case), self.jwks_host(status, document, local_key=True) as (port, _):
                unavailable(port)

    def test_jwks_document_limit(self):
        # Send valid JSON across the WASI streaming threshold on both sides of http-jwt's limit.
        limit = 256 * 1024
        document = json.dumps({"keys": [self.tokens["jwk"]]}).encode()
        for size, status, expected in [(limit, 200, b"ada"), (limit + 1, 503, b"")]:
            with self.subTest(size=size), self.jwks_host(200, document.ljust(size), "application/json") as (port, _):
                credential = "Bearer " + self.tokens["access"]["valid"]
                headers, body = self.call("GET", "/me/jwks", status, port=port, authorization=credential)
                self.assertNotIn("WWW-Authenticate", headers)
                self.assertEqual(body, expected)
                # The issuer works independently of the direct-key route.
                self.call("GET", "/me", 503, port=port, authorization=credential)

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
            # getresponse() detaches the socket on Connection: close. Keep it
            # for the rest of this POST so send() cannot open a new connection.
            with HTTPResponse(client.sock) as response:
                response.begin()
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
    host.run_tests()
