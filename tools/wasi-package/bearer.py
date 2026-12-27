"""Verify an independently linked application with disposable ES256 access tokens."""
from http.client import HTTPConnection
import json
import subprocess
import sys

from package import ROOT

DEMO = ROOT / "experiments/wasi-http"
sys.path.insert(0, str(DEMO))
from runtime_host import run_host
from wasmtime_host import READY, RUNTIME


def exercise_bearer(component, runtime=None):
    project = component.parents[2]
    tokens = json.loads(subprocess.check_output(["node", "tokens.mjs"], cwd=project))
    args = [runtime or component.parent / RUNTIME.name, "serve", "--addr", "127.0.0.1:0",
            "-S", "cli", "-W", "gc,exceptions,function-references"]

    def check(port, case, status, challenge=None, body=b""):
        headers = {"Authorization": "Bearer " + tokens["access"][case]} if case else {}
        client = HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            client.request("GET", "/me", headers=headers)
            with client.getresponse() as response:
                actual = response.status, response.getheader("WWW-Authenticate"), response.read()
                if actual != (status, challenge, body):
                    raise AssertionError(f"Unexpected response for {case}: {actual}")
        finally:
            client.close()

    key = json.dumps(tokens["jwk"])
    with run_host(args + ["--env", "VERIFY_JWK=" + key, component], READY, timeout=60) as port:
        check(port, None, 401, "Bearer")
        for case in ("otherKey", "otherType", "numericSubject", "nullScope", "expired"):
            check(port, case, 401, 'Bearer error="invalid_token"')
        check(port, "otherScope", 403, 'Bearer error="insufficient_scope", scope="profile"')
        check(port, "valid", 200, body=b"ada")
        check(port, "anotherSubject", 200, body=b"bob")
    off_curve = json.dumps(dict(tokens["jwk"], x="A" * 43, y="A" * 43))
    for config in ([], ["--env", "VERIFY_JWK=not-json"], ["--env", "VERIFY_JWK=" + off_curve]):
        with run_host(args + config + [component], READY, timeout=60) as port:
            check(port, "valid", 503)
    print(f"Verified bearer challenges, scope, subject and key configuration on {component}")
