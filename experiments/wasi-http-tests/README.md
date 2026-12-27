# Shared HTTP contracts on Wasmtime

From the repository root run `python3 experiments/wasi-http-tests/test.py -v`.
The [component build](../wasi-http/README.md#build-the-components) runs
`./kotlin do packageWasiTests` (`.\kotlin.bat do packageWasiTests` on Windows).
It uses the HTTP modules directly and omits the demo's crypto backend.
To use an existing `build/wasi-http/tests.wasm` without invoking the build,
run `python3 experiments/wasi-http-tests/test.py --prebuilt -v`.
See [running prebuilt components](../wasi-http/README.md#run-prebuilt-components)
for the runtime requirements and CI jobs.

Each selected case starts two Wasmtime hosts on ephemeral loopback ports.
One runs the original Kotlin assertions against `wasiClient`. The other
serves the same case's handler through `wasiHandler`. The client allows
8 MiB per body to cover a 4 MiB multipart file and its framing. A failed assertion, missing
response or empty catalog fails the run.

Wasmtime gives each request its own component instance. The
[case list](src/Main.kt) selects tests from `EngineContract`,
`SocketContract` and `EndpointsContract`. For streaming cases each pair
of hosts gets a fresh temporary directory mounted at `/contract`. In the
shared tests one peer marks progress and the other observes it. In memory
this uses a coroutine state flow. In Wasmtime each step appends one byte
to a file, and the other peer checks its length. All payloads travel over HTTP.

The second SSE event and second typed value wait for the client to read
the first. A multipart upload waits for the server to read the first part
of its file. The backpressure test counts 64 KiB chunks produced while
the client pauses. The duplex echo sends each piece only after its predecessor
returns. [WASI-specific cases](src/Duplex.kt) cover a two-byte echo whose
length is known and a suspended upload. The producer must stop on the first
chunk when the reader leaves, explicit discard, an unread response, a
failing block, an early refusal or cancellation while waiting for headers.
The response cannot be read after the exchange.

Cases that require a shared coroutine job, an exception handler or multiple
servers remain outside this fixture. The [demo tests](../wasi-http/test.py)
exercise live streaming and SSE independently.

Python also sends every wire request from `BytesContract` to the server
and checks the handler's observation or the host's HTTP rejection.
The [driver](test.py) records Wasmtime's three differences. It removes the
fragment from `/a#b` and rejects a raw quote and braces in the request
target and a percent-escaped host.
