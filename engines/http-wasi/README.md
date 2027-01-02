# HTTP on a WASI host

The [handler](src/WasiHandler.kt) and [client](src/WasiClient.kt) run in a
WASI 0.2 HTTP component. The host owns the sockets. Both example apps
use the same [HTTP bindings](../../wasi/wasi-bindings/world.wit), dispatcher and
HTTP adapter. The demo adds its crypto bindings separately.

## A component

Enable the [WASI component plugin](../../wasi/tests/consumers/toolchain/README.md#use-the-plugin-in-another-toolchain-project)
in a `wasm-wasi/app` that depends on `http-wasi`. By default the plugin
looks for the top-level property `impl.app`. A complete handler can be as
small as this.

```kotlin
package impl

import http.*

val app: HttpHandler = { Response(Status.Ok, body = Content("Hello")) }
```

The [standalone example](../../wasi/tests/consumers/toolchain/app/src/Main.kt)
uses `val app = routes(...)`. The plugin adapts the handler with `wasiHandler`.
To customize request buffering, expose the result of `wasiHandler(...)`
directly as in the [demo](../../wasi/examples/wasi-http/src/Main.kt). Both forms
work with `internal` or public visibility.

To select another property, such as `internal val service` in package
`example.shop`, set the fully qualified name in `module.yaml`.

```yaml
plugins:
  wasi-component:
    enabled: true
    handler: example.shop.service
```

The [generator](../../tools/wasi-package/entrypoint.py) writes a Kotlin source
file in the build directory. Kotlin checks that it can access the property
and that its type is supported. A private property is visible only in its
own file, so compilation fails.

Run `./kotlin do packageWasiTests` for the
[component build](../../wasi/examples/wasi-http/README.md#build-the-components)
without crypto. Toolchain generates `wasi-bindings` from the shared HTTP world.
The generated entry passes the host's two handles to `bindings.invokeHandle`.
This keeps private WIT resource constructors in the generated module.
The dependency order is
`wasi-bindings` → `wasi-dispatcher` → `http-wasi` → application.

On macOS arm64 run `./kotlin do exportWasi` to get an editable
[standalone project](../../wasi/tests/consumers/toolchain/README.md).
The Toolchain test (`./kotlin do testWasiConsumer`) and
[Gradle KMP test](../../wasi/tests/consumers/gradle/README.md) compile
the same application outside this checkout. Both declare only `http-wasi`
and resolve the other libraries transitively from a temporary Maven repository.

## Exchange lifetime

* Each synchronous call runs inside [`runWasi`](../../wasi/wasi-dispatcher/src/WasiLoop.kt).
  Child coroutines can use delays, timeouts and `Poll.Pollable.awaitReady()`.
  Awaiting a pollable transfers ownership to the dispatcher. It closes the
  resource when ready or cancelled. A suspension with neither a runnable
  continuation nor a host subscription cannot progress.
* By default `wasiHandler` buffers known lengths up to 64 KiB. Other bodies
  stream once. A custom `bufferRequest` predicate can opt a request into
  buffering, in which case exceeding 64 KiB returns 413. The host signals
  disconnection through failed I/O. There is no separate disconnect callback.
  While a streamed body is incomplete, the adapter probes the output status
  every 50 ms, including when its producer is suspended without writing. A
  closed output cancels collection and runs the producer's cleanup. The timer
  ends with collection; buffered bodies do not start one. Once a declared
  length has been sent, probing stops because the host may close the stream
  normally before `OutgoingBody.finish`.
* If a handler leaves part of an upload unread, the adapter sends the
  response first. It then discards up to 64 KiB of further input with a
  250 ms timeout before releasing the request. This reduces the risk of
  losing an early response to a [connection reset](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.6).
* Inside a handler or another `runWasi` call, use `wasiClient(origin)`.
  A request's explicit origin takes precedence over that default.
  A client has no total body limit by default. Pass `maxBodyBytes`
  to bound each direction, including streamed bodies.
* The [demo](../../wasi/examples/wasi-http/src/Main.kt) chooses a deadline and
  upstream, and adds authentication examples. The adapter has no built-in
  handler deadline, destination or provider.

## Reading a response as it arrives

Use `exchange` to consume the response inside its block. For example, read
one chunk, then release the stream even if the server is still sending.

```kotlin
import kotlinx.coroutines.flow.firstOrNull

val first = client.exchange(request) { response ->
    response.body.chunks().firstOrNull()
}
```

The client reads on demand and writes the upload concurrently. A response
with a known length up to 64 KiB arrives whole if the upload is already
complete. During an upload even a short response streams, so the caller
can feed the next request chunk after seeing the previous one echoed.
For long-lived event streams use the SSE decoder inside the call. A chunk
can end anywhere in an event. Calling `client(request)` instead waits for
the whole response and needs memory for it.

As in the [Fetch client](../../docs/engines.md#42-one-call-step-by-step), the
response owns the upload. Reading to EOF, stopping early, skipping the body,
or cancelling the call releases the response and stops any unfinished upload,
including on a successful status. An upload failure while waiting for the
response or reading it reaches the caller with its original exception.
