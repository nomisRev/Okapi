"""Two processes share a slot. A third has a separate trust configuration with identical key IDs."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
from http.client import HTTPConnection

from probe import Coordinator, Host, Issuer, ROOT, Slot, sample, serve


@contextmanager
def deployment(keys):
    with serve(Issuer) as issuer, serve(Coordinator) as store:
        store.slot = Slot()
        issuer.reads, issuer.metadata, issuer.delay = [], {}, 0.2
        issuer.tag, issuer.body = '"same-tag"', {"keys": keys["keys"]}
        ports = dict(JWKS_PORT=issuer.server_port, UPSTREAM_PORT=store.server_port)
        yield issuer, store.slot, ports


def verify(port, token):
    with closing(HTTPConnection("127.0.0.1", port, timeout=10)) as client:
        client.request("GET", "/me/jwks", headers={"Authorization": "Bearer " + token})
        response = client.getresponse()
        response.read()
        return response.status


def peers():
    first = Host("server", runtime="wasmtime", prebuilt=True)
    second = Host("server", runtime="spin", prebuilt=True)
    for host in (first, second):
        host.prepare()
        host.artifact = ROOT / "build/phase412/server.wasm"
    a, b = sample("same"), sample("same")
    with deployment(a) as (issuer, shared, ports), deployment(b) as (other, isolated, alternative):
        with first.serve(**ports) as one, second.serve(**ports) as two, first.serve(**alternative) as three:
            for algorithm in ("ES256", "RS256"):
                token, alternate = a[algorithm], b[algorithm]
                with ThreadPoolExecutor(4) as pool:
                    responses = list(pool.map(verify, [one, two, one, three], [token] * 3 + [alternate]))
                assert responses == [200] * 4, responses
                assert len(issuer.reads) == len(other.reads) == 1
                assert shared.revision == isolated.revision == 1
                assert verify(one, alternate) == verify(two, alternate) == verify(three, token) == 401
                assert len(issuer.reads) == len(other.reads) == 1
                print(algorithm, "one issuer read per deployment, same kid and different keys kept separate")
            shared.reject = "read"
            assert verify(two, token) == 503 and verify(three, alternate) == 200
            assert len(issuer.reads) == len(other.reads) == 1
            print("Storage outage confined to the affected deployment")


if __name__ == "__main__":
    peers()
