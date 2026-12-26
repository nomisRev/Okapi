"""Run a freshly built component on a Wasmtime-assigned loopback port."""
from http.client import HTTPConnection
from pathlib import Path
import re
import selectors
import subprocess
import time
import unittest

HERE = Path(__file__).resolve().parent
WORK = HERE.parents[1] / "build" / "wasi-http"


class HttpComponent(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        subprocess.run([HERE / "build.sh"], check=True)
        runtime = WORK / "wasmtime"
        server = subprocess.Popen(
            [runtime if runtime.exists() else "wasmtime", "serve", "--addr", "127.0.0.1:0",
             "-S", "cli", "-W", "gc,exceptions,function-references", WORK / "server.wasm"],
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
        if output:
            print(output)

    def call(self, method, target, status, body=None):
        client = HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            headers = {} if body is None else {"Content-Type": "application/octet-stream"}
            client.request(method, target, body, headers, encode_chunked=body is not None and not isinstance(body, bytes))
            response = client.getresponse()
            self.assertEqual(response.status, status)
            return response.headers, response.read()
        finally:
            client.close()

    def test_query_and_utf8_response(self):
        headers, body = self.call("GET", "/hello?name=Ren%C3%A9+%26+Ada", 200)
        self.assertEqual(headers.get_content_type(), "text/plain")
        self.assertEqual(body.decode(), "Hello, René & Ada!")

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
        for size in [1, 4096, 4097, 65536]:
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
