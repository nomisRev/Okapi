"""Verify an independently linked application with disposable ES256 and RS256 access tokens."""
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
    args = [runtime or component.parent / RUNTIME.name, "serve", "--addr", "127.0.0.1:0",
            "-S", "cli", "-W", "gc,exceptions,function-references"]
    for alg in ("ES256", "RS256"):
        tokens = json.loads(subprocess.check_output(["node", "tokens.mjs", alg], cwd=component.parents[2]))
        exercise_key(args, component, tokens)
        print(f"Verified {alg} challenges, scope, subject and key configuration on {component}")


def exercise_key(args, component, tokens):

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
        for case in ("otherKey", "otherAlgorithm", "otherType", "numericSubject", "nullScope", "expired"):
            check(port, case, 401, 'Bearer error="invalid_token"')
        check(port, "otherScope", 403, 'Bearer error="insufficient_scope", scope="profile"')
        check(port, "valid", 200, body=b"ada")
        check(port, "anotherSubject", 200, body=b"bob")
    jwk = tokens["jwk"]
    if jwk["kty"] == "RSA":
        invalid = [json.dumps(dict(jwk, e="AQ")), json.dumps(dict(jwk, alg="PS256"))]
    else:
        invalid = [None, "not-json", json.dumps(dict(jwk, x="A" * 43, y="A" * 43))]
    for bad_key in invalid:
        env = ["--env", "VERIFY_JWK=" + bad_key] if bad_key else []
        with run_host(args + env + [component], READY, timeout=60) as port:
            check(port, "valid", 503)
