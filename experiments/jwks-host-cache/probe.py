"""Drive signed requests over the existing WASI runtime harness."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
from http.client import HTTPConnection
from http.server import ThreadingHTTPServer
import json
from pathlib import Path
import subprocess
import sys
from threading import Thread
from time import sleep

from coordinator import Coordinator, Handler, Slot, check_fencing

ROOT = Path(__file__).resolve().parents[2]
DEMO = ROOT / "experiments/wasi-http"
sys.path.insert(0, str(DEMO))
from runtime_host import Host


def sample(suffix):
    src = (DEMO / "jwks.mjs").read_text()
    for kid in ("ec", "rsa"):
        src = src.replace(f"'{kid}', generateKeyPairSync", f"'{kid}{suffix}', generateKeyPairSync")
    return json.loads(subprocess.check_output(["node", "--input-type=module", "-"], input=src.encode()))


class Issuer(Handler):
    def do_GET(self):
        env = self.server
        env.reads.append((self.path, self.headers.get("If-None-Match"), "Authorization" in self.headers))
        if env.delay:
            sleep(env.delay)
        if env.body is None:
            return self.answer(503)
        headers = {"Content-Type": "application/jwk-set+json", "ETag": env.tag, **env.metadata}
        if self.headers.get("If-None-Match") == env.tag:
            return self.answer(304, headers=headers)
        self.answer(200, json.dumps(env.body).encode(), headers)


@contextmanager
def serve(handler):
    with ThreadingHTTPServer(("127.0.0.1", 0), handler) as server:
        Thread(target=server.serve_forever, daemon=True).start()
        try:
            yield server
        finally:
            server.shutdown()


def exercise(runtime, a, b):
    host = Host("server", runtime=runtime, prebuilt=True)
    host.prepare()
    host.artifact = ROOT / "build/phase412/server.wasm"
    with serve(Issuer) as issuer, serve(Coordinator) as store, host.serve(
            JWKS_PORT=issuer.server_port, UPSTREAM_PORT=store.server_port) as port:

        def reset():
            store.slot = Slot()
            issuer.reads, issuer.metadata, issuer.delay = [], {}, 0
            issuer.tag, issuer.body = '"a"', {"keys": a["keys"]}
            return store.slot

        def request(token):
            with closing(HTTPConnection("127.0.0.1", port, timeout=10)) as client:
                client.request("GET", "/me/jwks", headers={"Authorization": "Bearer " + token})
                response = client.getresponse()
                body = response.read().decode()
                if response.status == 200:
                    assert body == ("bob" if token in (a["RS256"], b["RS256"]) else "ada"), body
                if response.status == 503:
                    assert response.getheader("WWW-Authenticate") is None
                return response.status

        def check(name, statuses, expected, reads):
            calls = store.slot.calls
            print(runtime, name, statuses, "issuer", len(issuer.reads), "host", len(calls), flush=True)
            assert statuses == expected, (statuses, expected, calls, issuer.reads)
            assert len(issuer.reads) == reads, issuer.reads
            assert all(p == "/jwks.json" and not auth for p, _, auth in issuer.reads)
            assert all(token not in (store.slot.payload or "") for token in (old, new))

        for algorithm in ("ES256", "RS256"):
            old, new = a[algorithm], b[algorithm]
            slot = reset()
            issuer.delay = 0.18
            with ThreadPoolExecutor(4) as pool:
                cold = list(pool.map(request, [old] * 4))
            check(algorithm + " concurrent cold", cold, [200] * 4, 1)
            issuer.delay = 0
            cold_calls = len(slot.calls)
            check("warm", [request(old) for _ in range(20)], [200] * 20, 1)
            assert slot.revision == 1 and len(slot.calls) == cold_calls + 20
            check("claims", [request(a[k]) for k in ("otherIssuer", "otherAudience", "otherScope")],
                  [401, 401, 403], 1)

            slot = reset()
            results = [request(old)] + [request(new) for _ in range(12)] + [request(old)]
            check("budget", results, [200] + [401] * 9 + [503] * 3 + [200], 10)
            assert all(tag == '"a"' for _, tag, _ in issuer.reads[1:])
            issuer.tag, issuer.body = '"both"', {"keys": a["keys"] + b["keys"]}
            slot.time = 60
            check("rotation", [request(a["unknownKid"]), request(new), request(old)], [401, 200, 200], 11)
            issuer.tag, issuer.body = '"b"', {"keys": b["keys"]}
            slot.time = 360
            check("retire", [request(old), request(new)], [401, 200], 12)

            slot = reset()
            issuer.metadata = {"Age": "240"}
            assert request(old) == 200
            issuer.body = None
            slot.time = 59
            assert request(old) == 200 and len(issuer.reads) == 1
            slot.time = 60
            check("outage", [request(old), request(new), request(old)], [200, 503, 200], 2)
            slot.time = 659
            assert request(old) == 200
            slot.time = 660
            check("hard expiry", [request(old), request(new)], [503, 503], 4)

        slot = reset()
        issuer.metadata = {"Cache-Control": "max-age=15, must-revalidate"}
        assert request(old) == 200
        slot.time = 15
        issuer.body = None
        check("mandatory validation", [request(old), request(old)], [503, 503], 2)

        slot = reset()
        assert request(old) == 200
        issuer.tag, issuer.body = '"bad"', {"unexpected": True}
        check("invalid replacement", [request(new), request(old)], [503, 200], 2)
        slot.time = 1
        issuer.tag, issuer.body = '"empty"', {"keys": []}
        check("empty replacement", [request(new), request(old)], [401, 401], 4)
        assert issuer.reads[2][1] == '"a"'

        slot = reset()
        issuer.body = {"keys": [dict(key, extension="omitted") for key in a["keys"]]}
        assert request(old) == 200 and "omitted" not in slot.payload
        issuer.metadata = {"Cache-Control": "no-store"}
        slot.time = 300
        check("one use", [request(old), request(old)], [200, 200], 3)
        assert "keys" not in slot.payload and issuer.reads[-1][1] is None
        assert json.loads(slot.payload)["left"] == 8
        slot = reset()
        slot.revision, slot.payload = 1, "invalid"
        check("broken record", [request(old)], [503], 0)
        slot = reset()
        slot.reject = "read"
        check("store offline", [request(old)], [503], 0)
        slot.reject = "claim"
        check("coordination offline", [request(old)], [503], 0)
        slot.reject = "finish"
        check("publish failed", [request(old)], [503], 1)
        assert slot.payload is None


if __name__ == "__main__":
    check_fencing()
    first, second = sample("A"), sample("B")
    for name in sys.argv[1:] or ("wasmtime", "spin", "wash"):
        exercise(name, first, second)
