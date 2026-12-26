# A typed HTTP endpoint in a WASI component

Wasmtime accepts a connection and invokes the component's
`wasi:http/incoming-handler@0.2.9`. [Main.kt](src/Main.kt) converts the
host request into an HTTP request, calls two ordinary typed-http routes
and hands the response back. The host owns the listener.

## Run

From the repository root, build and test over a loopback connection.

```sh
python3 experiments/wasi-http/test.py -v
```

To leave the server running after the build on Apple Silicon, use

```sh
build/wasi-http/wasmtime serve --addr 127.0.0.1:8080 -S cli -W gc,exceptions,function-references build/wasi-http/server.wasm
```

In another terminal try

```sh
curl -i 'http://127.0.0.1:8080/hello?name=Ren%C3%A9'
curl -i -H 'Content-Type: application/octet-stream' --data-binary 'hello' http://127.0.0.1:8080/echo
```

[build.sh](build.sh) also works on its own. It needs the repository's
Kotlin toolchain, Cargo, curl, tar and shasum. It downloads checksum-pinned
sources and a Preview 1 reactor adapter. On Apple Silicon it fetches
Wasmtime 52.0.1 and wasm-tools 1.264.0 into `build/wasi-http`. Elsewhere
provide both on PATH and use `wasmtime` in the command above.
Tested with Cargo 1.92.0 on macOS arm64.

The build uses [Kotlin's HTTP sample](https://github.com/Kotlin/sample-wasi-http-kotlin/tree/9fa5b53c74046a27f3f3e15e743832d2ba57dfb3)
for its resolved WIT dependencies and [Kotlin's binding generator](https://github.com/Kotlin/wit-bindgen/tree/2a4877c7a2c486700501b79b76fde0ad75aee4e2)
for [our world](world.wit). A separate Toolchain project under `build/`
links the repository's HTTP module and keeps generated Kotlin out of the
ordinary test suite.

## Limits

* Request and response bodies are buffered up to 64 KiB. Read one more
  byte to distinguish an exact fit from an oversized upload, including a
  chunked request. The echo endpoint requires a nonempty body.
* The component sets the response before writing the body. The
  [WASI output stream](https://github.com/WebAssembly/wasi-io/blob/main/imports.md)
  accepts at most 4096 bytes per blocking write and flush.
* The entry point is synchronous. Handlers that stay suspended and
  streamed responses return 501. The experiment has no outgoing HTTP,
  disconnect propagation, SSE, WebSockets or authentication.
