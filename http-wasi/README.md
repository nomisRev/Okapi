# HTTP on a WASI host

The [handler](src/WasiHandler.kt) and [client](src/WasiClient.kt) run in a
WASI 0.2 HTTP component. The host owns the sockets. These experimental
modules build in the component project because the WIT world determines
the Kotlin binding types.

## A component

Add `../../http-wasi` as a dependency of a `wasm-wasi/app` like the
[test component](../experiments/wasi-http-tests/module.yaml). Supply an
entry point in package `impl`.

```kotlin
package impl

import bindings.IncomingHandler
import http.*
import http.wasi.wasiHandler

private val greeting: HttpHandler = { Response(Status.Ok, body = Content("Hello")) }

object IncomingHandlerImpl : IncomingHandler by wasiHandler(greeting)
```

In the [component build](../experiments/wasi-http/build.sh), the
`--tests` branch shows how to assemble a component without crypto.
The script generates `wasi-bindings` once for the component's world.
Kotlin's pinned generator expects the application's handler in the same
module as the WIT imports. The build moves the export to the app and
passes its handler to the generated ABI adapter. This keeps private WIT
resource constructors in the generated module. The dependency order is
`wasi-bindings` → `wasi-dispatcher` → `http-wasi` → application.

## Exchange lifetime

* Each synchronous call runs inside [`runWasi`](../wasi-dispatcher/src/WasiLoop.kt).
  Child coroutines can use delays, timeouts and `Poll.Pollable.awaitReady()`.
  Awaiting a pollable transfers ownership to the dispatcher. It closes the
  resource when ready or cancelled. A suspension with neither a runnable
  continuation nor a host subscription cannot progress.
* By default `wasiHandler` buffers known lengths up to 64 KiB. Other bodies
  stream once. A custom `bufferRequest` predicate can opt a request into
  buffering, in which case exceeding 64 KiB returns 413. The host signals
  disconnection through failed I/O. There is no separate disconnect callback.
* If a handler leaves part of an upload unread, the adapter sends the
  response first. It then discards up to 64 KiB of further input with a
  250 ms timeout before releasing the request. This reduces the risk of
  losing an early response to a [connection reset](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.6).
* Inside a handler or another `runWasi` call, use `wasiClient(origin)`.
  A request's explicit origin takes precedence over that default. The
  client finishes uploading before reading the response unless the host
  closes the upload early, for example when the peer answers 413. It bounds
  both uploads and buffered responses by `maxBodyBytes`, 64 KiB by default.
  Use the server adapter for streaming responses and SSE. The client
  currently reads the entire response before returning.
* The [demo](../experiments/wasi-http/src/Main.kt) chooses a deadline and
  upstream, and adds authentication examples. The adapter has no built-in
  handler deadline, destination or provider.
