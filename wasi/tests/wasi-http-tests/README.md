# Shared HTTP contracts on Wasmtime, Spin and wasmCloud

From the repository root run `python3 wasi/tests/wasi-http-tests/test.py -v`.
The [component build](../../examples/wasi-http/README.md#build-the-components) runs
`./kotlin do packageWasiTests` (`.\kotlin.bat do packageWasiTests` on Windows).
It uses the HTTP modules directly and omits the demo's crypto backend.
To use an existing `build/wasi-http/tests.wasm` without invoking the build,
run `python3 wasi/tests/wasi-http-tests/test.py --prebuilt -v`.
The default runtime is Wasmtime. On Linux and macOS add `--runtime spin`
or `--runtime wash` to either command.
See [running prebuilt components](../../examples/wasi-http/README.md#run-prebuilt-components)
for the runtime requirements and CI jobs.

The contracts use two host processes on ephemeral loopback ports.
One runs the original Kotlin assertions against `wasiClient`. The other
serves the same case's handler through `wasiHandler`. The client allows
8 MiB per body to cover a 4 MiB multipart file and its framing. A failed assertion, missing
response or empty catalog fails the run.

The [case list](src/Main.kt) selects tests from `EngineContract`,
`SocketContract` and `EndpointsContract`. Wasmtime and Spin start a new
pair per case. Since `wash dev` compiles the component on every launch,
wash reuses one pair for the cases in the catalog. Between calls the driver
atomically replaces `/contract/case`. Both peers read the name at the start
of each request. The catalog, raw HTTP and early refusal checks still run
in separate hosts.

Each pair gets a fresh temporary directory mounted at `/contract`. In the
shared tests one peer marks progress and the other observes it. In memory
this uses a coroutine state flow. In WASI each step appends one byte
to a per-case progress file, and the other peer checks its length. All
payloads travel over HTTP.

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
servers remain outside this fixture. The [demo tests](../hosts/test.py)
exercise live streaming and SSE independently.

## Raw HTTP

The [driver](test.py) sends every request from `BytesContract`. It prints
differences from the shared expectations and checks the exact observations
recorded for [Wasmtime](../hosts/wasmtime_host.py),
[Spin](../hosts/spin_host.py) or [wash](../hosts/wash_host.py).
An unexpected change in either direction
fails the run. A disconnect before the response is distinct from HTTP 400.

To check the original expectations directly, run

```sh
python3 wasi/tests/wasi-http-tests/test.py --runtime spin --prebuilt --strict-raw SharedContracts.test_raw_http -v
```

This diagnostic exits with a failure for each known difference, six on
Spin 4.4.0, five on wash 2.14.0 and three on Wasmtime 52.0.1. See the
[wire comparison](../../examples/wasi-http/runtimes.md#what-differed-on-the-wire).
