"""One embedded component. Compare per-invocation stores with a reused local verifier."""
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager, ExitStack
import json
import sys
import wasmtime as w
import wasmtime.component as c

from fixture import OUT, Slot, check_fencing, check_rotation, hosts, measure, sample


def run(count, issuer, store):
    config = w.Config()
    config.wasm_gc = config.wasm_function_references = config.wasm_exceptions = config.wasm_component_model = True
    engine = w.Engine(config)
    component = c.Component.from_file(engine, OUT / "wit.wasm")
    linker = c.Linker(engine)
    linker.add_wasip2()
    linker.add_wasi_http()
    with linker.root() as root:
        with root.add_instance("typed-http:cache/coordinator@0.1.0") as host:
            host.add_func("exchange", lambda ctx, command: json.dumps(store.slot.execute(command)))

    @contextmanager
    def guest(mode, token):
        with w.Store(engine) as instance:
            wasi = w.WasiConfig()
            wasi.inherit_stderr()
            wasi.env = [("JWKS_PORT", str(issuer.server_port)), ("UPSTREAM_PORT", str(store.server_port)),
                        ("MODE", mode), ("TOKEN", token)]
            instance.set_wasi(wasi)
            instance.set_wasi_http()
            app = linker.instantiate(instance, component)
            probe = app.get_func(instance, "probe")

            def invoke():
                status = probe(instance)
                probe.post_return(instance)
                return status

            yield invoke

    a, b = sample("A"), sample("B")
    for mode in ("local", "wit", "http"):
        def fresh(token=a["ES256"]):
            with guest(mode, token) as request:
                return request()

        issuer.tag, issuer.body = '"a"', {"keys": a["keys"]}
        issuer.delay = .12
        store.slot = Slot(1, wait=mode == "http")
        issuer.reads.clear()
        with ExitStack() as stack, ThreadPoolExecutor(4) as pool:
            requests = [stack.enter_context(guest(mode, a[alg])) for alg in ("ES256", "RS256") * 2]
            cold = list(pool.map(lambda invoke: invoke(), requests))
        print(mode, "cold", cold, "issuer", len(issuer.reads), "calls", len(store.slot.calls), flush=True)
        assert cold == [200] * 4
        assert len(issuer.reads) == (4 if mode == "local" else 1)
        issuer.delay = 0
        if mode == "local":
            with guest(mode, a["ES256"]) as request:
                assert request() == 200
                measure("reused local", count, request, issuer, store, False)
        assert fresh() == 200, (mode, store.slot.calls, issuer.reads[-1:])
        for delay in (0, .010):
            issuer.delay = delay
            measure(f"fresh {mode} delay={delay}", count, fresh, issuer, store, mode == "local")
        if mode == "local":
            continue
        check_rotation(fresh, issuer, a, b, True)
        assert all(t not in store.slot.value for t in (a["ES256"], b["RS256"]))
        for generation, fault in enumerate(("expired", "ambiguous"), 2):
            store.slot = Slot(generation, fault)
            assert fresh(b["ES256"]) == 503
            assert store.slot.revision == int(fault == "ambiguous")
            if fault == "ambiguous":
                assert fresh(b["ES256"]) == 200
        store.slot = Slot(4)
        issuer.metadata = {"Cache-Control": "no-store"}
        before = len(issuer.reads)
        assert fresh(b["RS256"]) == fresh(b["RS256"]) == 200
        assert len(issuer.reads) == before + 2
        assert json.loads(store.slot.value)["document"] is None
        issuer.metadata = {}
        store.slot = Slot(5)
        issuer.body = None
        before = len(issuer.reads)
        assert fresh(b["ES256"]) == fresh(b["ES256"]) == 503
        assert len(issuer.reads) == before + 1
        print(mode, "rotation, publication failures, no-store and retry delay passed", flush=True)


if __name__ == "__main__":
    check_fencing()
    with hosts() as pair:
        run(int(sys.argv[1]) if len(sys.argv) > 1 else 100, *pair)
