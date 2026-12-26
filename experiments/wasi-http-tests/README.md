# Shared HTTP contracts on Wasmtime

From the repository root run `python3 experiments/wasi-http-tests/test.py -v`.
The [component build](../wasi-http/README.md) runs in `--tests` mode.
It uses the HTTP modules directly and omits the demo's crypto backend.

Each selected case starts two Wasmtime hosts on ephemeral loopback ports.
One runs the original Kotlin assertions against `wasiClient`. The other
serves the same case's handler through `wasiHandler`. The client allows
4 MiB per body to cover the 3 MiB round trip. A failed assertion, missing
response or empty catalog fails the run.

Wasmtime gives each request its own component instance. The
[case list](src/Main.kt) selects tests from `EngineContract` and
`EndpointsContract` that use a single `served` handler and can communicate
over HTTP alone. Tests that share a coroutine, channel or mutable state
between peers need a different harness. The [demo tests](../wasi-http/test.py)
exercise live streaming and SSE separately.

Python also sends every wire request from `BytesContract` to the server
and checks the handler's observation or the host's HTTP rejection.
The [driver](test.py) records Wasmtime's three differences. It removes the
fragment from `/a#b` and rejects a raw quote and braces in the request
target and a percent-escaped host.
