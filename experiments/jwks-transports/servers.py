"""Time live HTTP requests and verify concurrent cold reads on stock servers."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
from http.client import HTTPConnection
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

from fixture import OUT, Slot, check_rotation, hosts, measure, sample
from runtime_host import Host, loopback_hosts, run_host
import spin_host


@contextmanager
def native(variables, provision):
    with TemporaryDirectory() as temp:
        app = Path(temp)
        (app / "component.wasm").symlink_to(OUT / "native.wasm")
        manifest = spin_host.MANIFEST + 'key_value_stores = ["default"]\n'
        manifest += f"allowed_outbound_hosts = {json.dumps(loopback_hosts(variables))}\n"
        (app / "spin.toml").write_text(manifest)
        args = [spin_host.prepare(), "up", "--listen", "127.0.0.1:0"]
        if provision:
            args.extend(["--key-value", 'slot={"generation":1}'])
        for key, value in variables.items():
            args.extend(["--env", f"{key}={value}"])
        home = OUT / "spin-home"
        home.mkdir(exist_ok=True)
        with run_host(args, r"^Serving http://127\.0\.0\.1:(\d+)\s*$", cwd=app, timeout=120,
                      process_group=True, env={"HOME": str(home)}) as port:
            yield port


def server(runtime, mode, issuer, store):
    variables = dict(MODE=mode, JWKS_PORT=issuer.server_port, UPSTREAM_PORT=store.server_port)
    if mode == "native":
        return native(variables, True)
    host = Host("server", runtime=runtime, prebuilt=True)
    host.prepare()
    host.artifact = OUT / "http.wasm"
    return host.serve(**variables)


def fetch(port, token):
    with closing(HTTPConnection("127.0.0.1", port, timeout=10)) as client:
        client.request("GET", "/me/jwks", headers={"Authorization": "Bearer " + token})
        response = client.getresponse()
        body = response.read()
        if response.status == 200:
            assert body in (b"ada", b"bob")
        return response.status


def run(runtime, mode, count, issuer, store):
    a, b = sample("A"), sample("B")
    issuer.tag, issuer.body = '"a"', {"keys": a["keys"]}
    issuer.reads, issuer.delay = [], .12
    store.slot = Slot(1)
    if mode == "native":
        with native(dict(MODE=mode, JWKS_PORT=issuer.server_port), False) as port:
            assert fetch(port, a["ES256"]) == 503 and not issuer.reads
            print("absent slot refused")
    with server(runtime, mode, issuer, store) as port:
        def request(token=a["ES256"]):
            return fetch(port, token)

        for wait in ([False, True] if mode == "http" else [False]):
            store.slot = Slot(2 if wait else 1, wait=wait)
            issuer.reads.clear()
            with ThreadPoolExecutor(4) as pool:
                cold = list(pool.map(request, [a["ES256"], a["RS256"]] * 2))
            print(runtime, mode, "wait", wait, "cold", cold, "issuer", len(issuer.reads), "calls", len(store.slot.calls))
            assert cold == [200] * 4
            assert len(issuer.reads) == (4 if mode == "local" else 1)
        for delay in (0, .010):
            issuer.delay = delay
            measure(f"{runtime} {mode} delay={delay}", count, request, issuer, store, mode == "local")
        check_rotation(request, issuer, a, b, mode != "local")
        print(runtime, mode, "claims and rotation passed")


if __name__ == "__main__":
    with hosts() as pair:
        for runtime in sys.argv[2:] or ("spin", "wasmtime", "wash"):
            for mode in (["native", "local", "http"] if runtime == "spin" else ["local", "http"]):
                run(runtime, mode, int(sys.argv[1]), *pair)
