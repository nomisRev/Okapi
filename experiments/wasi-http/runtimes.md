# Running the Kotlin components on other WASI HTTP hosts

These are local compatibility measurements for the components built at
`5faf685`. The [automated runtime jobs](../../.github/workflows/wasi.yml)
now run the [shared harness](README.md#run-prebuilt-components) with
Wasmtime, Spin and `wash dev`. The other hosts were tested separately on ARM64.

The smallest check was to serve the [standalone app](../wasi-http-consumer/app/src/Main.kt)
and get `Hello René` from its suspending handler. The other two inputs were
`server.wasm` for the [demo](test.py) and `tests.wasm` for the
[shared contracts](../wasi-http-tests/README.md). Every host received the
same three files. Node required an extra transpilation step.

| Host | Platform | Demo (19) | Shared (37) | Raw HTTP (29) |
| --- | --- | ---: | ---: | ---: |
| Wasmtime 52.0.1 | macOS | 19 | 37 | 26 |
| Spin 4.4.0 | macOS and Linux | 19 | 37 | 23 |
| wasmCloud `wash dev` 2.14.0 | macOS and Linux | 19 | 37 | 24 |
| jco 1.44.0 on Node 22.22.2 and 24.20.0 | macOS | 17 | 32 | 26 |
| WasmEdge [PR 5170](https://github.com/WasmEdge/WasmEdge/pull/5170) (`-O0`) | Linux | 14 | 33 | 26 |

The raw column counts exact matches against the original `BytesContract`
expectations. The [driver](../wasi-http-tests/test.py) records three
differences for Wasmtime, six for Spin and five for wash. All three pass
all 29 with their host-specific expectations. All five hosts returned
413 while the client withheld the final upload chunk.
Only the Wasmtime demo forced 1 KiB write permits.

## What differed on the wire

These six requests account for every difference in the automated host
matrix. A disconnect means that the host closed the connection before
sending an HTTP response.

| Request | Shared expectation | Wasmtime | Spin | `wash dev` |
| --- | --- | --- | --- | --- |
| Fragment in `/a#b` | 400 | 200 with `/a` | 200 with `/a` | 200 with `/a` |
| Raw quote and braces in path | 200 | 400 | 400 | 400 |
| UTF-8 international host name | 400 | 400 | Disconnect | 400 |
| `Host: %78.example` | 200 with `x.example` | 400 | Disconnect | 400 |
| Missing `Host` | 400 | 400 | Disconnect | 500 |
| Two `Host` lines | 400 | 400 | 200 with first host | 200 with first host |

The Node shim returned 400 for raw UTF-8 in the path or query and
accepted two `Host` lines. The WasmEdge build rejected the quote and
braces and the escaped host with 400. A raw Latin-1 path returned 500.

On all three hosts that accepted two `Host` lines the handler saw the first
authority. [RFC 9112, section 3.2](https://www.rfc-editor.org/rfc/rfc9112.html#section-3.2)
requires 400 for missing or duplicate `Host` in HTTP/1.1. Keep that
expectation in the shared suite. Check this at the HTTP listener before
relying on a host for authority-based routing.

## Repeating the greeting

Run `./kotlin do testWasiConsumer` to produce `build/wasi-http/consumer.wasm`.
With one host running, request the greeting from another shell.

```sh
curl -sSf 'http://127.0.0.1:8080/hello?name=Ren%C3%A9'
```

The component exports `wasi:http/incoming-handler@0.2.9`. Its imports
include CLI, filesystem and I/O interfaces at 0.2.12. Disabling any of
GC, exception handling or function references in `wasm-tools validate`
made validation fail.

### Spin

[Spin's HTTP trigger](https://spinframework.dev/v4/http-trigger) runs the
app directly. Spin 4.4.0 [embeds Wasmtime 51.0.1](https://github.com/spinframework/spin/blob/v4.4.0/Cargo.lock#L12166-L12167).

```sh
spin up -f build/wasi-http/consumer.wasm --listen 127.0.0.1:8080
```

The full tests used a manifest with route `/...`, an
[outbound allowlist](https://spinframework.dev/v4/http-outbound) for the
required loopback ports and `--env` for each case. The streaming cases
used `--direct-mounts --allow-transient-write` with a fresh shared
directory mounted at `/contract`.

### wasmCloud

[wash 2.14.0](https://github.com/wasmCloud/wasmCloud/releases/tag/v2.14.0)
uses [Wasmtime 48.0.11](https://github.com/wasmCloud/wasmCloud/blob/v2.14.0/Cargo.lock).
Put `consumer.wasm` in an empty project and save this as `.wash/config.yaml`.
Run `RUST_LOG=info wash dev` there. Wait for `listening for HTTP requests`. The port
opens before the workload is ready.

```yaml
version: "2.14.0"
build:
  command: cp consumer.wasm component.wasm
  component_path: component.wasm
dev:
  address: 127.0.0.1:8080
  wasm_proposals: [gc, exception-handling]
wit:
  skip_fetch: true
workload:
  allowedHosts: []
```

The [test adapter](wash_host.py) uses `workload.environment.config`,
`workload.allowedHosts` and `dev.volumes` for variables, loopback access
and the shared directory. It binds to `127.0.0.1:0`, reads the assigned port
from `HTTP server listening` and waits for `listening for HTTP requests`
before sending a request. The latter message reports the configured port
zero. This tests the local development host only.

### Node

[`jco serve`](https://bytecodealliance.github.io/jco/advanced/performance/benchmarks/development-use-jco-serve.html)
failed on all three files with `exceptions proposal not enabled`.
In a disposable directory containing `consumer.wasm`, run

```sh
npm install --save-exact @bytecodealliance/jco@1.44.0 @bytecodealliance/preview2-shim@0.32.4
./node_modules/.bin/jco transpile consumer.wasm --bindgen-enable-wasm-exnref --out-dir out
```

Save this as `serve.mjs` and run `node serve.mjs`.

```js
import { HTTPServer } from "@bytecodealliance/preview2-shim/http"
import { _setEnv } from "@bytecodealliance/preview2-shim/cli"
import { _setPreopens } from "@bytecodealliance/preview2-shim/filesystem"

_setEnv({})
_setPreopens({})
const { incomingHandler } = await import("./out/consumer.js")
await new HTTPServer(incomingHandler).listen(8080, "127.0.0.1")
```

Both Node versions failed the same cases with `preview2-shim` 0.32.4.
The [isolated probes](jco/README.md) separate CLI support, HTTP parsing,
method spelling, stream readiness and cancellation. The raw counts use
the original expectations. The probes run separately from the CI hosts.

### Independent native engines

[WasmEdge 0.19.0](https://github.com/WasmEdge/WasmEdge/releases/tag/0.19.0)
validated all three files with `wasmedge validate --enable-component`.
Execution stopped at unresolved WASI CLI imports. An isolated Linux build of
[the proposed server](https://github.com/WasmEdge/WasmEdge/commit/0ea572b7d750a3f554358d7c0de0e61e59e64d10)
could serve them. That revision handles one connection at a time.

```sh
wasmedge serve --enable-component --addr 127.0.0.1:8080 consumer.wasm
```

The interpreter was built without LLVM and with C++ optimization disabled.
The shared contracts ran in batches with two host startup retries. Four
hit the 30 second Kotlin timeout (`megabytes`, `multipart`, `upload` and
`limit`). The demo returned 504 when relaying a body. The response limit, SHA-256
and both two-way streaming tests hit timeouts. A separate socket check on
`/stream` received three bytes before sending the rest of the upload and
read the remaining 128 KiB on the same connection. The full transfer took
23 seconds.

Rebuilding just the interpreter loop with `-O2` brought that transfer
down to about nine seconds. The `upload` contract, SHA-256 and response
limit tests passed on this targeted rerun. `megabytes` and `multipart`
still timed out and the relay still returned 504. The container expired
before the `limit` rerun finished. The table keeps the original results.
A timeout alone cannot identify the cause.

Wasmer 7.6.0 reported that the component model was disabled. WAMR 2.4.6
(`iwasm-gc-eh` under Rosetta) and wazero 1.12.0 rejected the binary
version. None reached an HTTP request with these files.
