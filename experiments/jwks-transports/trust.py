"""Run disposable Kotlin WASI guests with separate outbound TLS identities."""
from contextlib import contextmanager
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path
from tempfile import TemporaryDirectory
from time import monotonic

from fixture import OUT, Issuer, sample, serve
from coordinator_tls import certificates, coordinator
from servers import fetch
from runtime_host import run_host
import spin_host


@contextmanager
def guest(root, issuer, port, name, identity, ca="ca"):
    with TemporaryDirectory() as temp:
        app = Path(temp)
        (app / "component.wasm").symlink_to(OUT / "secure.wasm")
        targets = [f"http://127.0.0.1:{issuer.server_port}", f"https://127.0.0.1:{port}"]
        (app / "spin.toml").write_text(spin_host.MANIFEST + f"allowed_outbound_hosts = {json.dumps(targets)}\n")
        tls = f"""[[client_tls]]
component_ids = ["typed-http"]
hosts = ["127.0.0.1"]
ca_use_platform_roots = false
ca_use_webpki_roots = false
ca_roots_file = "{root}/{ca}.crt"
"""
        if identity:
            tls += f'client_cert_file = "{root}/{identity}.crt"\nclient_private_key_file = "{root}/{identity}.key"\n'
        (app / "runtime.toml").write_text(tls)
        args = [spin_host.prepare(), "up", "--listen", "127.0.0.1:0", "--runtime-config-file", "runtime.toml",
                "--env", f"DEPLOYMENT={name}", "--env", f"JWKS_PORT={issuer.server_port}", "--env", f"CACHE_PORT={port}"]
        home = OUT / "spin-home"
        home.mkdir(exist_ok=True)
        with run_host(args, r"^Serving http://127\.0\.0\.1:(\d+)\s*$", cwd=app, timeout=120,
                      process_group=True, env={"HOME": str(home)}) as listener:
            yield lambda token: fetch(listener, token)


def run(root, issuer):
    certificates(root)
    a, b = sample("same"), sample("same")
    issuer.tag, issuer.body = '"same"', {"keys": a["keys"]}
    issuer.reads, issuer.metadata, issuer.delay = [], {}, 0
    with coordinator(root) as cache:
        port = cache.server_port
        with guest(root, issuer, port, "east", "east") as request:
            issuer.delay = .12
            with ThreadPoolExecutor(4) as pool:
                status = list(pool.map(request, [a["ES256"], a["RS256"]] * 2))
            issuer.delay = 0
            east = cache.slots["east"]
            print("east", status, east.calls, issuer.reads)
            assert status == [200] * 4 and len(issuer.reads) == 1
            assert request(a["RS256"]) == 200
            assert request(b["ES256"]) == 401
            assert len(issuer.reads) == 1
            cache.fault = "slow"
            start = monotonic()
            assert request(a["RS256"]) == 503
            assert cache.blocked.is_set() and monotonic() - start < 2
            cache.release.set()
            cache.fault = None
            assert request(a["RS256"]) == 200 and len(issuer.reads) == 1
            print("bounded wait and recovery passed")
        calls = len(east.calls)
        for identity, ca in ((None, "ca"), ("west", "ca"), ("east", "unrelated")):
            with guest(root, issuer, port, "east", identity, ca) as request:
                assert request(a["ES256"]) == 503 and len(issuer.reads) == 1
        assert cache.denied == 1 and not cache.slots["west"].calls and len(east.calls) == calls
        print("missing certificate, wrong deployment and untrusted server refused")
        issuer.body = {"keys": b["keys"]}
        with guest(root, issuer, port, "west", "west") as request:
            cache.fault = "disconnect"
            assert request(b["RS256"]) == 503
            cache.fault = None
            assert cache.slots["west"].revision == 1
            assert request(b["RS256"]) == 200 and request(a["RS256"]) == 401
            assert len(issuer.reads) == 2
            print("independent keys and lost acknowledgement passed")
            west = cache.slots["west"]
            west.value = east.value
            assert request(a["ES256"]) == 503 and len(issuer.reads) == 2
            print("misrouted record refused")
        claim = dict(op="Refresh", generation=east.generation, revision=east.revision)
        ticket = east.execute(json.dumps(claim))["ticket"]

    with coordinator(root, port) as restarted:
        current = restarted.slots["east"]
        assert current.generation != east.generation and current.value == east.value
        late = json.dumps(dict(claim, op="commit", ticket=ticket, value="discard"))
        assert current.execute(late)["outcome"] == "lost"
        with guest(root, issuer, port, "east", "east") as request:
            issuer.body = {"keys": a["keys"]}
            assert request(a["ES256"]) == 200 and len(issuer.reads) == 2
            assert request(a["unknownKid"]) == 401
            assert issuer.reads[-1] == ("/jwks.json", '"same"', False)
            assert current.revision == east.revision + 1
        print("restart, ownership and conditional revalidation passed")


if __name__ == "__main__":
    with TemporaryDirectory() as temp, serve(Issuer) as issuer:
        run(Path(temp), issuer)
