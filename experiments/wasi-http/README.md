# A typed HTTP endpoint in a WASI component

Wasmtime accepts a connection and invokes the component's
`wasi:http/incoming-handler@0.2.9`. [Main.kt](src/Main.kt) uses
[http-wasi](../../http-wasi/README.md) to serve ordinary typed-http routes.
The host owns the listener and outgoing sockets.

## Run

The tests need Python 3 and Node for the loopback fixture and ES256 test
tokens. Install the Rust target once, then run from the repository root.

```sh
rustup target add wasm32-wasip2
python3 experiments/wasi-http/test.py -v
python3 experiments/wasi-http-tests/test.py -v
```

To leave the server running after the build on Apple Silicon, use

```sh
build/wasi-http/wasmtime serve --addr 127.0.0.1:8080 -S cli -W gc,exceptions,function-references build/wasi-http/server.wasm
```

In another terminal try

```sh
curl -i 'http://127.0.0.1:8080/hello?name=Ren%C3%A9'
curl -i -H 'Content-Type: application/octet-stream' --data-binary 'hello' http://127.0.0.1:8080/echo
curl -N http://127.0.0.1:8080/events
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
links the repository's HTTP module and compiles the same `kmp-jwt` sources
on WASI without the optimal provider. It keeps generated Kotlin out of the
ordinary test suite. The pinned wasm-tools can still compose the
[crypto component](../wasi-crypto/README.md) but warns that its compose
command is deprecated in favour of [wac](https://github.com/bytecodealliance/wac).

The second command builds a separate [engine test component](../wasi-http-tests/src/Main.kt)
with `build.sh --tests`. It reuses the dispatcher and HTTP adapter with a
world that needs neither the crypto import nor a Rust crypto backend.

## When a handler suspends

The host calls a synchronous function. A handler can return immediately.
If it waits for a clock, a stream or an outgoing HTTP response,
[WasiLoop](../../wasi-dispatcher/src/WasiLoop.kt) runs other ready continuations for this request.
When the queue empties it calls [WASI poll](https://github.com/WebAssembly/wasi-io/blob/main/wit/poll.wit)
with the pending subscriptions. The host wakes the loop when at least one
is ready. Completion and cancellation both release the subscription.
`GET /slow` cancels a five-second delay after 20 ms, then resumes again.
There is no general scheduler for external callbacks or detached work.

The route has two seconds to produce a response. That deadline excludes
reading the buffered request and collecting the response stream. After
setting the status and headers the component can only end a failed stream.
A disconnect becomes visible on the next failed host I/O operation.
When an upload is still arriving, the adapter sends the response and
then discards up to 64 KiB of remaining input for up to 250 ms. This
gives an early 413 time to reach the client before closing the request.

## What the tests exercise

* `POST /echo` requires a nonempty binary body. Buffered bodies have a
  64 KiB limit. One extra byte distinguishes an exact fit from an oversized
  upload even without a content length.
* `GET /empty` checks the unbuffered path. A request with no body gives
  `Content.Empty` and a 204. A request carrying data gives a 400.
* `POST /stream` echoes binary data before the upload finishes. It has no
  total size limit. Reads and writes use at most 16 KiB per call and obey
  the [host's write permits](https://github.com/WebAssembly/wasi-io/blob/main/wit/streams.wit).
  The adapter flushes between flow elements and finishes the stream at its declared length.
  `GET /events` sends two SSE ticks 350 ms apart.
* `GET /proxy?name=Ada` and `POST /relay` use the typed
  [WASI client](../../http-wasi/src/WasiClient.kt) to call `/hello` and `/echo` on
  `127.0.0.1`. Supply `--env UPSTREAM_PORT=...` to Wasmtime or these routes
  return 503. Both routes set a 64 KiB limit in each direction and read
  their responses in full.
* `POST /duplex` and `GET /first` use the same host-selected port with
  no total byte limit. The first forwards the upload to `/stream` and
  relays its response as it arrives. The test peer changes the case of
  ASCII letters. The test sends `AbC` and waits for `aBc` before sending
  another 128 KiB. The second route reads one event from `/events` and
  releases the upstream connection while the feed is still open.
* `POST /sha256` hashes binary data. `POST /verify` reads a compact JWT as
  `text/plain` and returns `valid` or `invalid`. Without a trusted public JWK
  from `--env VERIFY_JWK=...` it returns `unconfigured`. The issuer is
  `https://issuer.example` and the audience is `wasi-demo`. This diagnostic
  does not protect the other routes. There is no signing or WebSocket engine.
