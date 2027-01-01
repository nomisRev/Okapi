# Engines: the lifecycle of an exchange and its structured concurrency

An engine puts an `HttpHandler` on a network. A **server engine** calls a handler for every request that arrives.
A **client engine** is a handler: it sends the request it is called with and returns the response. What a program
holds is an `HttpClient` that is made of that handler: it decides how long a response lives (section 4.4).

This document says what every engine does, so that a handler, a middleware and a typed endpoint behave the same
whichever engine runs them. It is written for two readers: someone who writes a handler and wants to know what
cancels it and where its failures go, and someone who writes the next engine and needs to know what to build.

Every rule has a number. [Conformance](#10-conformance) maps each rule to the test that checks it, and says which
rules no test checks yet.

**Status.** On the JVM, Netty serves and calls HTTP/1.1 and HTTP/2. The JDK and OkHttp
are also available as clients. On Kotlin/JS and WasmJS, `http-fetch` calls `fetch` and serves through
a Fetch handler, Node, Bun (with the Node adapter) or Deno. See [WebSocket support](../issues/55-websocket-clients.md)
for the protocols each runtime can open. The experimental [WASI component](../experiments/wasi-http/README.md)
serves through the host's HTTP interface and streams requests and responses with `wasiClient`.
[Open points](#11-open-points) lists what is not built.

Run `scripts/test-live.sh` with Node, npm, Bun and Deno installed. It exercises
the same Kotlin tests compiled to JavaScript and WasmJS on each runtime, including a second Deno run
with `node:http2`. Bun 1.5.0 preserves leading slashes on its Node server
but collapses them in Fetch. The client refuses a path starting with `//`
before sending it through Bun's built-in Fetch. Empty segments elsewhere
are preserved. See the [wire example](../upstream-issues/bun/fetch-path.mjs).

For static files on Kotlin/JS, KotlinX IO looks up Node modules with `require`.
An ES module running on Node or Bun can preload [node-io.mjs](../http-fetch-live/node-io.mjs)
as the test script does. Fetch itself needs no such preload.

---

## 1. Terms

| Term | Meaning |
|---|---|
| handler | `typealias HttpHandler = suspend (Request) -> Response`. A server's routes are one, a client engine is one, and a middleware turns one into another. |
| client | `HttpClient`: a handler with a server at its other end. It gives a response whole, or to a block. An engine makes one, and `HttpClient(handler)` makes one in memory. |
| exchange | One request and its response, from the first byte of the request to the last byte of the response. |
| call | One use of a client: `client(request)` or `client.exchange(request) { … }`. It is one exchange, or several when a middleware asks again. |
| origin | Where a request goes: scheme, host and port. `Request.origin`. |
| peer | Who is at the other end of the connection: an address and a port. `connection()`. |
| whole body | `Content.Bytes`: all the bytes are in memory. |
| streamed body | `Content.Stream`: a cold `Flow<ByteString>` that reads the connection while it is collected. |

## 2. The model

```kotlin
data class Request(method, path: List<String>, query, headers, body: Content, origin: Origin? = null)
data class Response(status: Status, headers, body: Content)
sealed interface Content { Empty; Bytes(bytes); Stream(length: Long?, chunks: Flow<ByteString>) }
typealias HttpHandler = suspend (Request) -> Response
```

Three properties of this model decide most of what follows:

1. **A handler is a suspending function.** It runs inside a coroutine that somebody owns, so cancellation has
   exactly one meaning: the owner no longer wants the result.
2. **A streamed body is a `Flow`, and a `Flow` is collected after the function that returned it.** The handler has
   returned when the first chunk of its response is produced. Somebody still has to collect the flow, and the rules
   below say who, in which coroutine, and what happens when nobody does.
3. **A streamed body is the connection.** It is not a copy of what came over the connection. It can be collected
   once, a slow collector slows the sender down, and leaving it leaves the connection in the middle of a message.

## 3. The server

### 3.1 The lifetime of a server

A server is a resource of a `ResourceScope`, which its function takes from the context:

```kotlin
resourceScope {
    val server = nettyServer(routes(...), port = Port(8080))   // listening when this returns
    awaitCancellation()
}                                                         // stopped when the scope ends
```

So a function of your own that starts one says `context(_: ResourceScope)`, and a scope that is not the nearest is named:
`context(outer) { nettyClient(origin) }`.

**S1. A server listens when its function returns and has stopped when its scope has ended.** `Server.port` is the
port it got, which matters when it asked for any (`port = null`).

**S2. Stopping is graceful, in this order:**

1. The server takes no new connection.
2. Connections that wait for a request are closed. A response that is being written says `Connection: close`.
3. The server waits `grace` (5 seconds unless given) for the exchanges it is in, and for those that begin meanwhile: a
   request whose body was still arriving, or one that came on a connection after a response that kept it. A response
   written from step 1 on says `Connection: close`, and no request is taken after it on its connection (RFC 9112, 9.6).
4. The exchanges that are left are cancelled, and the server waits for them to end.
5. All connections are closed and the threads of the engine are given back.

In HTTP/2 a client is told with `GOAWAY` which of its requests are answered, and sends the others to another connection (RFC 9113, 6.8). The
connection is closed when its last stream ends.

A handler therefore sees a stopping server only as a cancellation, and only after `grace`.

### 3.2 The coroutine tree

```
the caller's ResourceScope ── finalizer: stop(grace) ─────────────┐
                                                                  │ waits, then cancels
SupervisorJob "exchanges" (owned by the server, not a child) ◄────┘
 ├── exchange 1 ── handler(request) ── then: collect response.body
 ├── exchange 2
 └── …
```

**S3. An exchange is one coroutine.** It calls the handler and then, in the same coroutine, collects the stream of
the response and writes it to the connection. There is no second coroutine for the body. Everything the handler
starts with `coroutineScope { }` is a child of the exchange and ends with it.

**S4. Exchanges are siblings under a supervisor.** One exchange that fails does not cancel another one, and does
not stop the server.

**S5. The exchanges are not children of the coroutine that started the server.** The link between the two is the
finalizer of the resource (S2). So a handler that fails cannot cancel the code that started the server, and
cancelling that code reaches the handlers through `stop(grace)`: they get their grace period first.
A `Job` in the `context` of a server would be the parent of its exchanges in place of that supervisor, and undo this: cancelling it ends them
without their grace, `stop` does not wait for them, and one handler that fails cancels it and with it every exchange after (S4). So a server
refuses one when it starts, with an `IllegalArgumentException`, as `flowOn` does. `fetchHandler` is the other case: it has no resource, it is
given a scope, and its exchanges end with that scope.

**S6. On one connection of HTTP/1.1, exchanges run one after another, in the order of the requests.** A client that sends its
next request before it has read the response (pipelining) is made to wait: the next handler is called when the
response before it is written. Exchanges of different connections run concurrently.
In HTTP/2 an exchange is a stream, and the streams of a connection run concurrently too.

### 3.3 The context of an exchange

**S7. The context of an exchange is, later entries replacing earlier ones:**

1. the supervisor of the exchanges,
2. the dispatcher of the engine: on Netty the event loop of the connection,
3. `Connection`, when the engine knows the peer (section 8),
4. the `context` that the server was given, which has no `Job` (S5).

On Netty a handler that blocks holds up every connection of its event loop, and in HTTP/2 the other requests of its client. Put the
call that blocks in `withContext(Dispatchers.IO) { … }`: only that request pays for a dispatch. `nettyServer(handler, context = Dispatchers.IO)` does it for
every handler, at the cost of a dispatch for every request, so it is not the default and not the advice. Without a dispatcher of its own a handler
starts at once on the thread that read its request, with no dispatch in between.

**S8. A context that a middleware sets covers the call of the handler, and not the stream of the response.**
`withContext(X) { next(request) }` has returned before the stream is collected (property 2 of the model).
For ordinary coroutine metadata, `chunks.flowOn(X)` sets `X` on the producer. Leave the job out of `X`.

On the JVM, take care with thread locals. With kotlinx.coroutines 1.11.0 a suspended producer using
`flowOn` on the same dispatcher [left OpenTelemetry or ThreadLocal state on a Netty event loop](../upstream-issues/kotlinx-coroutines/1-flowon-context/ISSUE.md#check-on-typed-http).
Where the handler and writer need the same context, keep it on the exchange from the start. Check the
thread again after completion, even when the producer saw the right value.

### 3.4 One exchange, step by step

1. **The head arrives.** The engine reads the request line and the headers.
2. **The engine may refuse it** without calling the handler (rule S13).
3. **The body is handed over whole or as a stream** (rule B1). The handler is called when that is decided: for a
   stream, as soon as the head is here.
4. **The handler runs** and returns a `Response`, raises, or is cancelled.
5. **The head of the response is written**, and flushed before the first chunk of a stream, so that a client that
   waits for events gets the status at once.
6. **A streamed body is collected and written chunk by chunk.** The next chunk is asked for when the one before it
   is on the connection (rule B4).
7. **What the handler left of the request is dropped** (rule B6), and the connection takes the next request or is
   closed.

### 3.5 Cancellation

**S9. Exactly three things cancel an exchange:**

| Who | When | What the handler sees |
|---|---|---|
| The client | Its connection ends before the response is all written, or it cancels the stream of the response. A connection that `idleTimeout` closes has ended too. | `CancellationException` at its next suspension point, in the handler or in the flow of its response. |
| The server | It stops, and the exchange is still running after `grace`. | The same. |
| The handler itself | `withTimeout`, or a child that fails. | Its own exception. This is **not** a cancellation of the exchange: see S11. |

A client that goes away is nobody's failure: it is not reported, and the supervisor does not see it.

**S10. Cancellation is cooperative.** A handler that never suspends is never cancelled, and a blocking call is not
interrupted. This is the rule of coroutines, and an engine does not add to it.

### 3.6 Failures

**S11. What a handler or its stream fails with goes to two places: the client, as far as HTTP still can say it, and
the `CoroutineExceptionHandler` of the server's `context`** (without one: the handler of uncaught exceptions of the
thread, on the JVM).

| What happens | The client gets | Reported |
|---|---|---|
| The handler throws before it returned a response. | `500` with no body. The connection goes on. | The exception. |
| The handler throws a `CancellationException` while the exchange is not cancelled (a `withTimeout` of its own). | `500`. | An `IllegalStateException` with that cancellation as its cause. |
| The handler returns a plain 1xx as a final response (RFC 9110, 15.2). | `500`. | An `IllegalStateException`. |
| The handler answers with a header that its runtime refuses to send: on Netty, a value that starts with a space or a tab, or holds a control character or DEL (H4). | `500`. | The runtime's exception: an `IllegalArgumentException` on Netty. |
| The stream of the response throws after the head was sent. | A body that ends too soon: the connection is closed, and a client of this library fails with `ConnectionFailed`. The status was sent and cannot be taken back. | The exception. |
| The stream of the response says a `length` and produces more or fewer bytes. | The same as a stream that throws. | A `LengthMismatch`. |
| Writing to the connection fails. | Nothing: it is gone. | Nothing. The exchange is cancelled (S9). |

**S12. A typed route never reaches S11 for an error that its endpoint declares.** `raise(error)` in a handler is a
response of the endpoint, and a request that cannot be read is answered by the route (400, 413, 415, or the case
that `malformed` names). S11 is for what nobody declared.

**S13. What an engine answers by itself.** The handler is not called for:

| Request | Answer |
|---|---|
| A method that is not a token (RFC 9110 §9.1). Any token is a method, and reaches the handler, except on `nodeServer`: Node's parser knows only the methods of `http.METHODS` and answers `400` to any other. An engine that carries only some methods says which in `EngineContract.methods`. | `400` |
| A target that cannot be read: it is neither a path nor the absolute form, an escape is not one, or the bytes are not UTF-8. This includes `OPTIONS *`. The absolute form, `GET http://host/x`, is read: its scheme and its host are taken over those of the connection and of `Host` (RFC 9112 §3.2.2 and §3.3). | `400` |
| HTTP/1.1 without `Host`, with two of them, or with one that is not a host and a port (RFC 9112 §3.2). | `400` |
| A request line or headers longer than the engine reads (Netty: 4096 and 8192 bytes, unless `decoder` says otherwise). | `414` / `431` |
| A head that is not here in time, or a short body that stops arriving before the handler is called (RFC 9110 §15.5.9): with the limits of section 8.4 on Netty, and by itself on Node. | `408` |
| Bytes that are not HTTP. | `400` |

After such an answer the connection is closed. On the JavaScript runtimes the runtime reads the request before this
library does, and some of these answers are the runtime's own (section 8).

### 3.7 Starting and stopping an application

Add `http-app` alongside the engine. A single application can run in a process,
in the caller's coroutine or in memory. Constructing it opens no sockets.

```kotlin
import http.*
import http.app.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.launch

val price = Endpoint.get("price").returns(ok(text()))
val pricing = serve {
    val cache = openCache()
    server.launch { cache.refreshPeriodically() }
    [price.server { cache.currentPrice() }]
}

fun main() = pricing.run(netty(port = Port(8080)), timeout = 30.seconds)
```

Here `openCache` installs the application's cache in Arrow's `ResourceScope`.
The setup lambda also gets a supervised `ServerScope`, a `Clock`, the outbound
`HttpClient`, and a `Tracer` and `Meter` that default to doing no recording.
Run application workers with `server.launch`. A failed launch reports to the
caller's coroutine exception handler or prints the failure. Siblings keep
running. Cancel individual jobs through the handles returned by `launch`.
Use `coroutineScope` inside a handler for work that belongs to the request.

A service with fixed routes can use a collection literal. For a service that
needs resources before it can be constructed, use `application { …; serve { … } }`.
Acquire resources in setup, before returning routes. Avoid installing resources
from a handler or worker into a setup scope that may already be closing.

```kotlin
val fixed: Application = [price.server { "25" }]

suspend fun checkPricing() {
    fixed.test { check(price() == "25") }
    fixed.use(netty(host = "127.0.0.1")) { listener ->
        exercise(listener.port)
    }
}
```

Here `exercise` is the caller's test against a real port. Both `netty()` and
`node()` request a free port by default. Supply an explicit port in a process.
For custom listeners, use `Engine(client = { … }) { handler, clock -> … }`.
Its bind function may acquire several listeners. `withClient { … }` replaces
outbound acquisition. The in-memory `test` accepts a clock and an upstream
handler and gives the check a client for the application. It reports uncaught
worker failures after cleanup, preserving a primary test or cleanup failure.

Each execution acquires its own outbound transport, runs setup and binds the
resulting routes. Only `run` installs Arrow SuspendApp signal handling. SIGTERM
or SIGINT cancels the process block. Embedded `use` ends on return, failure or
cancellation of its block. Both follow the same shutdown order.

1. After successful startup, wait for `drain` (zero by default). This delay
   keeps the listeners open. It publishes no readiness state. Applications
   mount their own [health routes](../issues/32-health.md).
2. Release bindings in reverse acquisition order. Each listener gets its own
   `grace` as described in S2. A request may still need a worker or a client.
3. Cancel and join workers. Release application resources in reverse order,
   then close the outbound transport. Failed startup skips the delay and
   unwinds the same scopes for the resources acquired so far.

The process `timeout` covers the entire signal shutdown including the drain,
all grace periods and finalizers. It defaults to infinity. A forced exit can
interrupt cleanup. SIGTERM tests cover JVM Netty and Node on JS and WasmJS.
macOS ARM64 runs the embedded tests. Cloudflare Workers have their own host.

## 4. The client

### 4.1 The lifetime of a client

```kotlin
resourceScope {
    val http: HttpClient = nettyClient("https://api.example.com")
    val users = UserApi.list.client(http)
}                                                         // its connections are closed here
```

**C1. A client engine is a resource too, where it owns connections.** `nettyClient` owns its connections and
closes them when its scope ends. `fetchClient` owns nothing, because the runtime owns the connections, and so it
is made without a scope. `javaClient` is either: built from a block, it owns the JDK's client and closes it with its
scope; given a JDK client, it leaves the closing to whoever made it. `okHttpClient` is the same with OkHttp's.

**C2. A call is structured: everything it starts ends before it returns.** Sending the request is a coroutine that
the response holds: it ends when the request is all sent, or is given up (C3), when the collection of its stream ends before the response does, or
when the call fails or is cancelled. The call returns after that. A streamed response is read inside the call, and it is over when the call is (C6), so the sending is too:
it has finished, or has been cancelled, when the call returns. Nothing runs in the background on behalf of a call
that returned, and nothing is held for it. The sending is not a child of the call, because a child would be waited
for: a block that stops reading would wait for a server that waits for it to read.

### 4.2 One call, step by step

1. **Where it goes.** The request goes to `request.origin`. Without one it goes to the origin that the engine was
   given, and in a browser to the origin of the page. With none of them the call fails with an
   `IllegalArgumentException` before anything is sent (rule R3).
2. **A connection.** Netty takes a waiting connection of that origin, the one used last first, or opens one. The
   pool is per origin and has no limit yet. With `fetch` the runtime chooses.
3. **The request is sent**, held by the response (C2). A streamed request body is collected here, in the caller's
   context, chunk by chunk as the connection takes them (rule B4).
4. **The head of the response arrives**, and the request goes on (C3). After a 2xx it is sent to its end. After another status
   it stops when the response is all here, and at once when the server says `Connection: close`. A connection whose request was stopped is not used again.
5. **The engine hands the body over whole or as a stream** (rule B1).
6. **The client reads it to its end, or gives it to the block** (section 4.4), and the call returns.

**C3. Full duplex.** A response is handed over when its head arrives, and the request goes on while it is read, so
that a server can answer with the stream of the request (RFC 9112, 9.5: a client stops sending when the server does
not want the rest and closes the connection).

When the response is all here and the request is not, the Netty client goes by the status, as curl does:

- **2xx**: the server took the request and can still be reading it, as one that answers `202` to an upload at once. The rest is sent, and the
  call returns when it is. A block of `exchange` has the response at once, and the call waits after the block. It waits no longer when the
  server closes, when the block fails, and when nothing more was sent for `lingeringTimeout`, 30 s by default: a server that does not read
  and does not close would hold the call for ever. `Duration.ZERO` gives the rest up at once.
- **Any other status, or `Connection: close`**: the rest is not sent.

A connection whose request was cut is closed. A block that feeds the stream of its request has to end that stream, or the call waits
`lingeringTimeout` for it. An engine says what the call waits for with `callWaitsFor`. `fetchClient` gives the rest up at
once whatever the status: `fetch` on Node closes the connection itself, and does not say so. Deno's would go on.

The [WASI client](../http-wasi/README.md) reads the response while it sends the request.
The response stream owns the upload. Reading to the end, leaving the stream early or
returning from `exchange` without reading it cancels any remaining upload and waits for
its cleanup. This also applies to an early 2xx.

A stream of the request that fails after the head fails the collection of the response, with its own exception, and after the whole response the call.
Node's `fetch` sends nothing of a request, its head included, before its body has a first chunk; a browser's
`fetch` is half duplex, and sends a stream only over HTTP/2. The JDK's client is half duplex, and so is OkHttp's
unless `okHttpClient(duplex = true)`, which is full duplex over HTTP/2 and fails a call that is answered in HTTP/1.1.

### 4.3 Cancellation and failures

**C4. Cancelling a call ends its exchange.** The connection is closed, or the `fetch` is aborted, and the server
sees a client that went away (S9). The connection is not used again.

| What happens | The call fails with |
|---|---|
| Nothing listens, the name does not resolve, the connection is refused. | `ConnectionFailed` |
| The connection ends before the response began, or before it ended. | `ConnectionFailed`, from the call or from the collection of the stream, whichever is running. |
| The response is not HTTP. | `ConnectionFailed` |
| The request says nowhere to go, and neither does the engine. | `IllegalArgumentException` |
| A request of `GET` or `HEAD` has a body, on `fetch` only: it cannot send one. | `IllegalArgumentException`, before anything is sent |
| The path has a segment `.` or `..`, on `fetch` only: a URL removes them. | `IllegalArgumentException`, before anything is sent |
| A header of the request cannot be sent (H4). | `IllegalArgumentException`, before anything is sent |
| The stream of the request throws. | That exception. The connection is closed. |
| The stream of the request lies about its `length`. | `LengthMismatch`. The connection is closed. |

The failures are in two families. An `IOException` (`kotlinx.io.IOException`, which is `java.io.IOException` on the JVM) is
the network's or the peer's, and the same call can go well when it is made again: `ConnectionFailed` and `LengthMismatch`. An `IllegalStateException` is a mistake in the code that called,
and the same call fails again: `StreamConsumed` (B2), `StreamOver` (4.4, B6), and the engine's refusals before anything
is sent. A `LengthMismatch` is not a `ConnectionFailed`: a stream is collected once, so a middleware that retries a
`ConnectionFailed` cannot send it again.

For an ordinary HTTP call the engine returns a `Response` for every status, including 500.
A refused WebSocket has no session. Engines that support signed handshakes
report a refusal of a signed request as `WebSocketRefused`, a `ConnectionFailed`
that retains the HTTP status and headers. The typed HTTP client adds `UnexpectedStatus` for a status that the endpoint does not
declare, and `Rejected` for a response that cannot be read as what the endpoint declares.

### 4.4 A response is whole, or it is given to a block

```kotlin
val response = http(request)                              // whole: the body is all here when the call returns

val first = http.exchange(request) { response ->          // as it arrives
    response.body.chunks().take(3).toList()
}                                                         // the stream is over here, and its connection is given back
```

An `HttpClient` has these two ways to answer a request and no third. There is no call that returns a response whose
body is still a connection, so there is nothing that a caller has to close, and nothing for a timer to watch.

**C5. A response whose body is a stream holds its connection until the collection of the stream ends.** This is
the rule of the engine:

| The collection | The connection |
|---|---|
| reaches the end of the body | is kept for the next request to that origin (Netty), or is the runtime's again (`fetch`). |
| is cancelled, or the collector throws | is closed: it is in the middle of a response. The server sees a client that went away. |

An engine does nothing for a stream that nobody collects: no timer and no finalizer. Rule C6 is why it does not
have to.

**C6. A stream does not outlive the call that opened it.** This is the rule of `HttpClient`, and it holds for
every engine, and in memory.

- `client(request)` collects the stream to its end before it returns. The body of the response is `Content.Bytes`
  or `Content.Empty`. It is read however long it is: a client reads what the server that it chose sends.
- `client.exchange(request) { response -> … }` hands the response to the block. When the block ends, by returning,
  by throwing or by being cancelled:
  - a stream that nobody began to collect is given up as `discard()` does (B7), so the engine closes its connection;
  - a collection that is still going on, in a coroutine that the block started and did not wait for, is cancelled.
    Its collector fails with a `StreamOver` that says that the block is over;
  - a stream that is collected later fails with the same exception, and touches no connection.
- The same holds for every response that a **middleware** got and did not hand on, as a retry does: it belongs to
  the call, and it is given up when the call ends. A middleware that wants the connection back sooner calls
  `discard()`.

How it works, for whoever writes an engine or a middleware: a call is an element of the coroutine context, as a
`Job` is. The handler that a client is made of tells the call of its coroutine about every stream that it returns.
So an engine has nothing to implement for C6, and a middleware stays a function of a handler. The one thing a
middleware must not do is call the next handler from a coroutine that is not the one it was called in, or a child of
it: there is no call there, and the client fails with an `IllegalStateException` that says so.

**C7. The typed client reads inside a call.**

- An endpoint whose response is whole has a client that is a function: `val get = UserApi.get.client(http)`. It
  reads the body inside the call and returns the value.
- An endpoint whose response is a `Flow` has a client that takes the block: `val export = UserApi.export.client(http)`,
  and then `export { users -> users.collect { … } }`. Which of the two an endpoint gets is decided by its type, at
  compile time. An error of the endpoint is raised before the block is called.
- An endpoint whose response has a stream inside a larger value, a download with the name of the file in a header,
  is not a `Flow` by its type. Its client is `endpoint.streaming(http)`, which takes the block for any endpoint.
  `endpoint.client(http)` refuses such an endpoint with an `IllegalStateException` **at run time, when the client is
  created**: see [Open points](#11-open-points).
- In every case it discards the body of a status that no case declares, of a case without a body, and of a streamed
  response that is refused by its headers.

## 5. Bodies

**B1. A body is handed over whole when the engine has all of it without waiting for long, and as a stream
otherwise.** Netty and Fetch buffer a known length up to 64 KiB. Netty can also receive the whole
body with the head. WASI buffers short known responses only once the upload has ended.
Otherwise even a short response must stream so the caller can use it to produce the next
request chunk. Code must not depend on which one it gets: `toByteString()`, `decodeToString()` and every
typed part read both.

**B2. A streamed body is collected once.** A second collection fails with a `StreamConsumed`. A body that
has to be read twice is read whole first.

**B3. `length` is a promise.** A stream that says a length is sent with `Content-Length` (except when HTTP/1.1 trailers require chunked framing), and the engine checks the
promise (S11, C4): one that produces more or fewer bytes fails with a `LengthMismatch`. A stream without one is sent in chunks, or ends where the connection ends for HTTP/1.0.

**B4. Backpressure is end to end.** The producer of a stream is asked for the next chunk when the one before it is
with the connection, and the connection is read when the collector has nothing left. A reader that waits holds the
writer back, with only the buffers on the way in between. A server reads up to 64 KiB of a request body that its
handler has not asked for, and no more, so that it sees a client that leaves (S9).

**B5. A response to `HEAD`, and one with status 204, 205 or 304, has no body**, whatever the handler answered. To
`HEAD` the `Content-Length` is the one the body would have had; a 205 says `Content-Length: 0` (RFC 9110, 15.3.6: a
server must not send content with it). A 204 and a 304 say no `Content-Length`: a 304 may say only the length of the 200
that it stands for, which the engine does not know, and should not say it (RFC 9110, 8.6 and 15.4.5). A 1xx is never a final response (RFC 9110, 15.2): a handler that answers one
has failed (S11).

**Server-sent events.** An [event stream](../issues/49-server-sent-events.md) is a
streamed HTTP response on every engine. The client reads it inside the call's block.
The [engine tests](../http-engine-tests/src/EngineContract.kt) withhold the second
event until the client has read the first and check cancellation when the reader leaves.

**Switching to WebSocket.** On Netty, Node, Deno and Workers, return `webSocket { … }` after checking
the path and credentials. The engine validates the handshake and browser origin.
The block receives whole messages and runs within the exchange lifetime. A bare
`Response(Status.SwitchingProtocols)` still fails.

| Protocol | Method seen by the handler | Success | Closure |
|---|---|---|---|
| HTTP/1.1 (RFC 6455, 4.2) | GET with Upgrade | 101 | The WebSocket owns this connection |
| HTTP/2 (RFC 8441, 3–5) | CONNECT on the requested path with `:protocol = websocket` | 200 | END_STREAM on this stream only |

Netty advertises extended CONNECT on its HTTP/2 connections. On Node enable
`nodeServer(app, webSockets = true)`, supply TLS for HTTP/2, and install
`ws@8.23.4` where the emitted JavaScript can import it. HTTP/2 on Node uses
the private `ws.setSocket` method to attach its frame codec. Keep the version
pinned and run the [live tests](../issues/52-node-websocket.md) on upgrades.
`denoServer` uses `Deno.upgradeWebSocket`. A Workers Fetch handler returns the
client half of a `WebSocketPair`. These runtimes perform the HTTP/1.1 upgrade.

**Opening a WebSocket.** The client passes a bodyless GET to
`client.webSocket(request) { … }`. An engine using extended CONNECT changes the
method on the wire. The socket lives until the block returns, fails or is cancelled.
Using a socket after its block ends throws `StreamOver`. This raw call uses only the supplied headers.
A [typed WebSocket](../issues/55-websocket-clients.md) asks for one credential
for the client's configured origin. Both forms bypass HTTP middleware.
Only a handshake challenge can ask the typed client to try again, before
the session starts. The browser cannot supply custom headers.
The [WebSocket suite](../http-engine-tests/src@webSockets/WebSocketContract.kt) checks the
handshake method, target, refusal, message delivery, byte limit and peer cleanup.

### WebSocket lifetime

A raw session reads and writes `WebSocketMessage`. The codecs in `.messages(...)`
give the same session a type in each direction. Both blocks supply Arrow's
`Raise<SocketEnd>`. For example, this echo handles a JSON null followed by a number.

```kotlin
val echo = WebSocketEndpoint("echo").messages(json<Int?>(), json<Int?>())
val route = echo.server { incoming.collect { send(it) } }

val result = echo.client(http) {
    send(null)
    send(42)
    incoming.take(2).toList()
}
```

A successful call returns `SocketResult.Value(listOf(null, 42))`. The block can
also return a single nullable value. If the socket ends first, the caller gets
a `SocketEnd`. In a surrounding `Raise<SocketEnd>`, use `result.bind()` to
propagate the end.

| Inside the block | On a message | On a peer Close | On a transport failure |
|---|---|---|---|
| `read()` | `SocketResult.Value(value)` | Returns `SocketEnd` | Returns `SocketEnd` |
| `receive()` | The decoded value | Raises the end | Raises the end |
| `incoming` | Emits the decoded value | Completes | Raises the end |

One reader owns the connection during a pull or collection. After `take` or
`first`, the next reader continues where the previous reader stopped. Concurrent
readers are an error. Each `send` waits for the engine to accept the message.
A write after closure raises the same end. Acceptance gives no delivery guarantee.

Inspect `termination` inside the session, including in `finally`. The first
observed end wins. `peer` preserves the received code and reason, including
application codes. A Close with no status has a null code. A disconnect without
a Close has a `failure` and no peer frame. `local` records a close requested by
the engine when enforcing a limit or stopping, if known. Simultaneous closes
can give the two peers different observations (RFC 6455, 7.1.5–6).

The session lets a pending pull finish and interrupts suspended work and its
children when it observes the end. A slow collector can be interrupted at a
suspension. An engine that pauses reads may first need the application to consume
buffered messages before it can see a Close. Cancellation by the caller, a
`Rejected` message and exceptions from application code still propagate.
A refused handshake fails before a session exists.

A coroutine already cancelled when it calls `send` or pulls a message leaves
the socket untouched. Cancellation cannot recall a write the engine accepted.
If cancellation races with a pending read, the message being handed off can
be lost. The engine can still deliver subsequent messages to a new reader.

To forward messages into a flow owned by the caller, use `channelFlow`. A
session normally uses a serial view of the dispatcher to order a pending read
and the close notification. Emitting directly into an enclosing `flow { }`
can violate its context requirement.

```kotlin
val numbers = channelFlow<Int?> {
    val output = this
    val result = echo.client(http) {
        send(null)
        send(42)
        incoming.take(2).collect { output.send(it) }
    }
    if (result is SocketEnd) result.failure?.let { throw it }
}
```

Buffer outside the session when the downstream consumer should drain messages
already forwarded. An inner `incoming.buffer()` runs a separate producer.
When the peer closes, cancellation can interrupt handoff to the collector.
Even with `channelFlow`, a suspended send to a full buffer can be interrupted.

**WebSocket conformance.** Run [Autobahn](../tools/autobahn/README.md) to
compare the Netty server and all three JVM clients over HTTP/1.1. OkHttp 5.5.1
can deliver malformed UTF-8 as decoded text, including in a Close reason.
Choose another engine if rejecting malformed text is essential.

**Preparing a method-bound credential.** A client engine that supports proofs
implements the `WebSocketClient.connect` overload with a suspending `prepare`
callback. It receives the destination without application headers. Proof-bound
credentials must be carried in headers. After negotiation
call `prepare(Method.GET)` for an HTTP/1.1 upgrade or `prepare(Method.CONNECT)`
for HTTP/2 once the peer enables extended CONNECT. Use the returned headers
on that request to that destination. A failure or cancellation during preparation
ends the attempt before sending the handshake. On an HTTP refusal, release the
connection or stream and throw `WebSocketRefused(status, headers)` without
waiting for a body. On acceptance, pass the response headers to
the session callback once. The common client handles the challenge and owns
the retry limit. Each invocation of `connect` makes one attempt.
Netty implements this for HTTP/1.1, HTTP/2 over TLS and h2c. OkHttp uses
HTTP/1.1. Node and Deno use `ws` for HTTP/1.1 and `node:http2` with `ws`
for extended CONNECT. The JDK and browsers refuse proof-bound calls.
See [DPoP support and limits](../issues/55-websocket-clients.md#dpop-at-the-handshake).

**B6. A request body lives as long as its exchange.** What the handler did not read when the response is sent is
dropped: up to 1 MiB is read and thrown away so that the connection can go on, and past that the connection is
closed. Collecting the request body after the response was sent fails with a `StreamOver`.

**B7. `Content.discard()` gives a body up without reading it.** It begins the collection and leaves it at once, so
the engine learns that nobody wants the rest. It does not wait for a byte, and a failure of the stream is swallowed.

### Response trailers

`Response.trailers` holds fields sent after the body, separately from `Response.headers`
(RFC 9110, 6.5). Declare each name once, with a suspending function that produces its value:

```kotlin
Response(
    status = Status.Ok,
    body = Content("hello"),
    trailers = ["X-Result" to { "complete" }],
)
```

The engine announces the names in `Trailer` before sending the body (RFC 9110, 6.6.2).
After successful body transmission it invokes the producers sequentially, once each, in
field order, and sends their values. Repeated names are preserved. A field's definition
must permit use in trailers. The producers run in the response writer's coroutine; they
are not detached tasks. Body failure or cancellation skips them. Failure in a producer
ends transmission, since the response status has already been sent.

Read received fields with `response.trailers.await()`. This does not read or discard the
body: first consume the body, or consume it concurrently with the wait. Waiting first in
the same coroutine can wait indefinitely. Once the body has been consumed successfully,
repeated reads return the captured fields, including after the exchange ends. Cancelling
one waiter does not cancel the body. A failed or abandoned body fails pending trailer
readers; fields that were never captured cannot be read after the exchange ends.
`client(request)` captures both body and trailers before returning.

`Trailers.Empty` means no fields; `Trailers.Unavailable` means the runtime cannot expose
them and `await()` throws `UnsupportedOperationException`. A whole-response call still
reads the body on such a runtime. Forwarding `Unavailable` sends no trailing fields: a
receiver capability marker does not require the downstream server to send trailers.
Captured empty fields become `Trailers.Empty`, preserving ordinary response framing.
`Trailers.received(names) { ... }` is the engine entry
point: the computation returns all received fields, even names that were not announced.
Copies retain trailers. Middleware changing body bytes must remove or replace trailers
that describe those bytes; remove them with `response.copy(trailers = Trailers.Empty)`.
Writers remove an old `Trailer` announcement and generate it from the attached values.
When client middleware replaces a body, inherited trailers are retained only if the
replacement consumed the original successfully. An unread or discarded source cannot
hold up or fail an independent replacement. Explicitly supplied replacement trailers
are evaluated normally. A second body collector is refused without affecting the first
collector or its trailing fields.

| Engine | Send response trailers | Receive response trailers |
|---|---|---|
| Netty | HTTP/1.1 chunked and HTTP/2; HTTP/1.0 refuses before headers are sent | yes, both protocols |
| OkHttp | — | yes, both protocols |
| JDK client | — | unavailable |
| Fetch (Node, Deno, browser, Workers) | refused before headers are sent | unavailable |

A server refusal is reported as a handler failure and a 500. HEAD and bodiless responses
on Netty suppress trailer producers. Attaching trailers selects chunked framing on
HTTP/1.1 even for an empty or known-length body; the stream's promised length is still
checked. On HTTP/2, Netty writes trailing HEADERS with END_STREAM (RFC 9113, 8.1).
Netty's HTTP/2 decoder removes the initial `Trailer` announcement; the received trailing
fields are still available. HTTP/1.1 and OkHttp retain the announcement. This is the
runtime's conversion behavior, not a reconstruction in `http`. The tested JDK client
rejects HTTP/1.1 trailer fields with `ProtocolException: CR expected` (reported as
`ConnectionFailed`); it reads the body over HTTP/2 but does not expose the trailing fields.

## 6. Headers

**H1. The headers of the framing are the engine's.** `Content-Length`, `Transfer-Encoding`, `Connection`,
`Keep-Alive` and `Host` in a `Request` or `Response` are ignored when a message is sent: the engine writes its own.
They do arrive: a handler sees the `Host` and the `Content-Length` that the client sent.

**H2. A header that is sent twice arrives with both of its values.** Whether as two pairs or as one pair with a
comma is the engine's: Netty keeps two pairs, and a JavaScript runtime joins them. `Header.….list()` reads both.

**H3. A header value of Latin-1 arrives as it was sent.** An engine gives a value to its runtime as it is, and each
runtime writes a character from U+0000 to U+00FF as one byte and reads a byte back as one character. Node's
`flushHeaders()` writes the head as UTF-8, so `nodeServer` sends it with an empty `Uint8Array` instead. What a runtime
does with spaces at the ends of a value, a control character or a character above U+00FF is its own:
`issues/18-header-value-ends-and-non-ascii.md` has what each one does. The JDK's client over HTTP/1.1 is the exception:
it writes a head as US-ASCII, so a character above U+007F goes out as `?` (`Http1Request`), and it reads a tab in a
value as a space (`Http1HeaderParser`). Over HTTP/2 it does neither. OkHttp refuses a value of a request with a
character above U+007F, with an `IllegalArgumentException`.

**H4. A header that cannot be sent is refused, and never makes another header.** `Headers` keeps a name and a value as
they are given, and does not look for a CR, an LF or a NUL. The runtime does, whatever `http` does: a client's call fails
with an `IllegalArgumentException` before anything is sent, and a handler's response becomes a 500 (S11). `fetch` trims a
CR or an LF at the ends of a value instead of refusing it. An engine on a runtime that does not check must check itself:
a CR and an LF end the line of a header on HTTP/1.1, and what follows is read as another one (RFC 9110, 5.5).

## 7. A request is complete

A request says where it goes. Who is calling is not part of the request: the request does not say it, the engine
sees it.

```kotlin
data class Origin(val scheme: Scheme, val host: String, val port: Port = scheme.defaultPort)   // Origin("https://api.example.com")
class Connection(val address: String, val port: Port)                                          // suspend fun connection(): Connection?
```

**R1. `Origin` is a scheme (`http` or `https`), a host in lower case, and a port.** A port that is not written is
the one of the scheme. An IPv6 address has no brackets in `host` and has them in text. A host name is written in
the letters of DNS: an internationalised name is written as `xn--…`.

**R2. On a server, `request.origin` is where the client sent the request:** the scheme that the engine sees and
the host and port that the request named (`Host`, or the URL that the runtime gives). It is `null` only for a
request that named no host: HTTP/1.0, or HTTP/1.1 on a runtime that lets such a request in.

Two things it is **not**:

- It is not verified. `Host` is whatever the client wrote. Code that builds links or makes a security decision from
  it must compare it with the hosts that the server is known under.
- It is not the original request behind a proxy. A reverse proxy or a load balancer that ends TLS sends `http` and
  often its own idea of the host, and says the original in `Forwarded` or `X-Forwarded-*`. The engine does not read
  those headers, because only the deployment knows whether they can be trusted. That is a middleware.

**R3. On a client, a request goes to its `origin`.** Without one it goes to the origin that the engine was given.
An origin in the request wins over the one of the engine, so one client can call several origins, and Netty keeps
the connections of each.

**R4. A request that no engine carries has the origin it was made with.** A typed client makes requests without
one. A handler called in memory, in a test or by another handler, therefore sees `origin == null` and
`connection() == null`. Code that needs either must say what it does without.

**R5. `connection()` is the peer of the connection: an address and a port.** It is `null` in memory (R4) and on a
runtime that does not say who is calling (section 8). Behind a proxy the peer is the proxy.

**R6. Whether a request came over TLS is `request.origin?.secure`**, with the caveat of R2: it is what the engine
sees, and behind a proxy that ends TLS the engine sees `http`.

## 8. What each runtime gives

The rules above are what a handler can rely on. This section is what it cannot, per runtime. "Function" is
`fetchHandler(scope, handler)`: the function that a platform calls for each request, which is what a Cloudflare
Worker exports. **No Worker has been deployed for this project**: the Function column is what `http-fetch` does,
tested in a browser against a `fetch` that calls the function directly, and the facts about the platform are from
its documentation.

### 8.1 Servers

| | Netty | `nodeServer` | `denoServer` | Function (Workers style) |
|---|---|---|---|---|
| Listens on a socket | yes | yes | yes | no: the platform calls the function |
| `connection()` | the peer | the peer | the peer | **`null`** |
| `request.origin` | scheme `http`, host from `Host` | scheme `http`, host from `Host` | scheme `http`, host from `Host` | the URL of the request, as the platform gives it |
| HTTP/1.1 without `Host` | `400` | `400`, by Node | let in, `origin == null` | the platform's |
| Two `Host` headers | `400` | `400` | `400`, by Deno | the platform's |
| A method | any token | those of `http.METHODS`; any other is `400`, by Node | any token | the platform's |
| Path segments `.` and `..` | arrive as they were sent | arrive as they were sent | removed before the handler | removed before the handler |
| A target is read from | the bytes, UTF-8 | the bytes, as Node gives them | Deno's WHATWG URL: no other is given | the platform's URL |
| A byte past ASCII in a target | read as UTF-8; `400` when it is not UTF-8 | `400`, by Node | read as UTF-8; `400` when it is not UTF-8 | the platform's |
| `#` or `\` in a target | `400` | `400` | a fragment is dropped and `\` is `/`, by Deno | the platform's |
| `"{}\|^`` ` `` in a target | arrive as they were sent | arrive as they were sent | arrive as they were sent | the platform's |
| `Host` in UTF-8, or with userinfo | `400` | `400` | let in: Deno makes the name an A-label and drops the userinfo | the platform's |
| The absolute form, `GET http://host/x` | read, with the scheme and host of the target | read, with the scheme and host of the target | read, with the scheme and host of the target | the platform's |
| `OPTIONS *` | `400` | `400` | reaches the handler as the path `["*"]`, because Deno gives it a URL that cannot be told from one for that path | the platform's |
| A header sent twice | two pairs | one pair, joined with a comma | one pair, joined | one pair, joined |
| Client gone cancels the exchange | yes | yes | yes | when the platform says so |
| Stop with `grace` | yes | yes | yes | no: the platform ends the function |
| A client that takes long | closed after 75 s in which it does nothing (`idleTimeout`); no limit for a head that goes on, unless `headersTimeout` is given (section 8.4) | Node's: `408` after 60 s for a head and after **5 minutes for a whole request, an upload that goes on included**; 5 s between two requests; none for a response that is not read | no limit, and Deno has no option for one: use a proxy | the platform's |
| Configured with | `bootstrap`, `ssl`, `http2`, `decoder`, `pipeline`: Netty's types | `options` and `configure`: those of `http.createServer`, and the server | `options`: those of `Deno.serve` | the platform's |
| Client certificates | `ssl = { trustManager(ca).clientAuth(…) }` | `options` with `ca` and `requestCert`, not tested here | no | the platform's |
| HTTP/2 | with TLS, for a client that offers it (`http2 = null`: not); without TLS with `h2c = true` | with TLS, for a client that offers it (`http2 = false`: not); never without TLS, where Node's server of HTTP/2 speaks nothing else | with TLS, for a client that offers it | the platform's |
| TLS | `tls = Certificate(…)`, PEM; the origin says `https` | `tls = Certificate(…)`, a server of `node:http2` with `allowHTTP1`, or of `node:https` with `http2 = false`; its origin is read from `:authority` | `tls = Certificate(…)`; HTTP/2 with a client that offers it, and its origin is read from `:authority` | the platform's |

`BytesContract` in `http-engine-tests` writes these bytes to each server and holds every row above that it can see: Netty
in `NettyBytesTest`, Node, Bun and Deno in `http-fetch-live`, each with the differences of its column.

The [WASI tests](../experiments/wasi-http-tests/README.md#raw-http) send the same bytes to Wasmtime 52.0.1,
Spin 4.4.0 and `wash dev` 2.14.0. All three drop the fragment in `/a#b` and return 400 for a
target with a raw quote and braces. Wasmtime and wash return 400 for `Host: %78.example`.
Spin closes the connection for that request, a missing host or a raw UTF-8 international host name.
If `Host` is missing, wash returns 500. If two `Host` lines arrive, both Spin and wash pass
the first authority to the handler. RFC 9112, 3.2 requires 400 for a missing or duplicate `Host`.
The host owns the listener and supplies the scheme and authority.
The handler learns about a disconnect on the next
failed I/O operation. A suspended producer waiting for a timer can therefore outlive its peer.

On Node 22 and 24, the [experimental jco host](../experiments/wasi-http/jco/README.md)
passes the first of two `Host` lines and rejects raw UTF-8 in the path or query.
Its shim lowercases extension methods, so a route for `QUERY` misses.
An unbuffered request can arrive as a stream that yields no bytes if the host
reports EOF after the first read.

The [proposed WasmEdge server](../experiments/wasi-http/wasmedge/README.md)
serves one connection at a time and sends `Connection: close`. A request and
its response can still stream at the same time. The host rejects a backtick
in the path and `Host: %78.example` with 400. Reading a path containing a
raw Latin-1 `é` returns 500 when the host tries to supply a WASI string.

### 8.2 Clients

The experimental WASI adapter leaves connections to the host. Its optional
`maxBodyBytes` limits each direction independently, including streams. The default has
no total byte limit. Use `exchange` for incremental reads. Calling `client(request)`
collects the entire body into memory.

With [jco's Node shim 0.32.4](../experiments/wasi-http/jco/README.md#upstream-review),
dropping a response after its first event can leave the upstream sending.
The upstream source build closed that response. Dropping an unfinished
upload can still leave the peer waiting for more bytes.

| | Netty | `fetchClient` on Node and Deno | `fetchClient` in a browser |
|---|---|---|---|
| Connections | a pool per origin, owned by the client | the runtime's | the browser's |
| The rest of a request that was answered with a whole 2xx | sent, until it stands still for `lingeringTimeout` (C3) | not sent | not looked at |
| HTTP version, TLS | HTTP/1.1; TLS 1.2 and 1.3, the JVM's CAs and those of `trust`, the host name checked | the runtime's | the browser's |
| A request without an origin | goes to the engine's, or is refused | goes to the engine's, or is refused | goes to the engine's, else to the origin of the page |
| Response with `Content-Encoding` | bytes as they were sent, headers untouched | decoded by the runtime; the engine removes `Content-Encoding` and `Content-Length` | the same |
| A redirect | returned as it is | returned as it is | **status 0 and nothing else** |
| A streamed request body | sent in chunks | sent as a stream | Chromium only, and only over HTTP/2 or later |
| Headers the caller cannot set | `Host` and the framing (H1) | the same | also `Cookie`, `Origin`, `User-Agent`, `Referer` and the like |
| `Set-Cookie` in a response | visible | visible | not visible |
| Another origin | no restriction | no restriction | CORS: the browser asks the server first |
| A body with `GET` or `HEAD` | sent | `IllegalArgumentException`: `fetch` cannot send one | the same |
| Path segments `.` and `..` | sent as they are | `IllegalArgumentException`: a URL removes them | the same |

### 8.3 Workers-style runtimes in plain words

A Workers-style runtime is a platform that calls a function with a `Request` and expects a `Response`. There is no
socket, no listener and no process that the handler owns. For a handler this means:

1. **It does not know who is calling.** The function gets no connection, so `connection()` is `null`. On Cloudflare
   the address of the client is the header `CF-Connecting-IP`. Reading it is a decision of the deployment, like
   `Forwarded` in R2, and not something an engine does.
2. **It does not see the request as it was sent.** The platform parsed it first. Dot segments are gone from the
   path, repeated headers are joined, and a request that the platform does not accept never arrives. Rule S13 is
   mostly the platform's there.
3. **It has no say over the connection.** Keep-alive, the size of chunks, the version of HTTP and TLS are the
   platform's. So `Connection`-level behaviour of section 3 (S2, S6) does not apply: there is nothing to stop and no
   connection to order requests on.
4. **Its exchange is cancelled only when the platform says so.** `http-fetch` cancels an exchange when
   `request.signal` aborts or when the platform cancels the body of the response. On Cloudflare the signal is
   delivered by default for a compatibility date of 2026-11-17 or later, and needs the flag `enable_request_signal`
   before that. Without it a handler keeps running for a client that left.
5. **It lives inside the platform's limits.** CPU time per request, the size of a request body, the number of
   outgoing requests and of connections that wait for a response at the same time are limits of the platform and of
   the plan. An exchange that passes one is ended by the platform, and the handler is not told as a cancellation.
6. **Its coroutine scope is its own to end.** `fetchHandler(scope, handler)` starts each exchange in `scope`, under
   a supervisor. Nothing ends that scope: a Worker has no shutdown to hook into. Work that must outlive a response
   has to be given to the platform (`ctx.waitUntil`), which this library does not do yet.
7. **Calls to other services go through `fetch`.** `fetchClient(fetch = binding)` takes what to call in the place of
   the global `fetch`: a function, or an object with a `fetch` method, which is what a service binding is. Its method
   is called on it, as a binding requires.

### 8.4 Configuration, and limits on time

**An engine is configured with the types of its platform, and has the defaults of its platform**, but for `idleTimeout` below. This library adds a
parameter of its own only for what the platform cannot do correctly. So a setting that a new Netty or Node brings is there
without a change here, and the names are the ones that their documentation has.

```kotlin
nettyServer(
    routes(…),
    port = Port(8080),
    headersTimeout = 30.seconds,
    idleTimeout = 2.minutes,
    bootstrap = { option(ChannelOption.SO_BACKLOG, 1024) },
    decoder = { setMaxHeaderSize(32 * 1024) },
    pipeline = { addBefore("http", "mine", Mine()) },
)
```

**A default of our own needs all three of these**, or the default of the platform stays:

1. The platform leaves the choice open, or its default does harm. Netty is a toolkit to build a server with, so it leaves many choices to
   `http-netty`. Node and Deno are finished servers: their defaults stay, and this document says what they are.
2. It does not break a correct application.
3. One parameter turns it off.

`idleTimeout` on `nettyServer` meets them: Netty has no limit, a slow handler and a quiet response are not cut, and `Duration.INFINITE` turns it
off. `headersTimeout` does not meet the second for certain, because any value can cut a client that is only slow. So it is off.

- On `nettyServer`, `http2` begins with Netty's settings, 100 streams at once among them, and with one of our own that meets the three
  conditions: a window of 512 KiB for a stream, as in Jetty. Netty makes that of the connection almost twice as large. With its default of 64 KiB for both an upload is slow over a distance (0.6 MB/s at
  50 ms, where 512 KiB give 8.3), and one upload that nobody reads holds up all the others. `pipeline` is called for each
  connection of HTTP/1.1 and each stream of HTTP/2, so `addBefore("http", …)` works in both.
- A few settings are the engine's, and are set after yours: on Netty `AUTO_READ`, which is the backpressure of B4, and the
  handler of the bootstrap; on Node and Deno the port, the host and the certificate.
- The rules of this document hold for as long as the configuration leaves the engine's own handlers alone.
- Netty's types are a part of the API of `http-netty`: a new major version of Netty is one of `http-netty` too.

**Netty has no limit on time by default. `nettyServer` has one: a client that does nothing is closed after 75 seconds**, because most
servers have such a limit, and this one cuts neither a slow handler nor a quiet response. `idleTimeout = Duration.INFINITE` turns it off. 75
is longer than the 60 after which many load balancers drop an idle connection. `headersTimeout` is off until it is given: a server that the
internet reaches needs it, or a proxy in front. Netty's `ReadTimeoutHandler` and `IdleStateHandler` know bytes and not exchanges, so they also cut a client that is silent
because it waits for the handler. That is why these two are parameters:

| | Counts | Does not count | Then |
|---|---|---|---|
| `headersTimeout` | from the first byte of a head, or the start of a connection, to the end of the head | the time between two requests; a body | `408`, or nothing to a client that sent nothing, and the connection is closed. Over TLS the handshake is something: a client that says nothing after it gets a `408` |
| `idleTimeout` | the time in which a client does nothing while the server waits for it: between requests, for a body that the handler reads, to take a response | a slow handler; a quiet response; a slow client that goes on | the connection is closed, after `408` when a request was begun and the handler not called |

`idleTimeout` looks four times in its length, so a client that stops reading a response is closed up to a quarter later than it says.
A client that sends a body, or takes a response, a few bytes at a time is not cut by either. A handler, and a call of a client, take
`withTimeout`.

**On Node, `requestTimeout: 0` turns off `headersTimeout` too**, because the default of that is the smaller of 60 s and
`requestTimeout`. For long uploads give both: `{ requestTimeout: 0, headersTimeout: 60000 }`. A `headersTimeout` that is more than
a `requestTimeout` is refused by Node. Node's `server.timeout` knows bytes and not exchanges, like Netty's handlers.

**No engine limits the memory that all of its connections hold together.** That is for the size of the heap and for what stands in front of the server. On
`nettyServer` a connection of HTTP/1.1 holds up to about 64 KiB of a body that its handler has not asked for (B4), and all of a body that an endpoint reads
whole: 1 MiB at most, unless the body says another `limit(bytes)`. So a thousand clients that stop just before the end of 1 MiB fill a heap of 1 GiB.
Ktor and http4k on Netty have no such limit either: Ktor reads up to 1 MiB ahead of a handler, and http4k holds a body of up to 10 MiB before it calls one.

Run a server on the JVM with `-XX:+ExitOnOutOfMemoryError`, under something that starts it again. Without it, an event loop of Netty that runs out of memory
ends, nothing starts it again, and the process is there and answers nobody. A heap for the connections that are expected, a lower `limit(bytes)`,
and a proxy that limits connections keep it from coming to that.

The KDoc of each function says what each setting does at its edges. What other servers do is in `issues/21-timeouts.md`.

## 9. Writing an engine

An engine is done when its tests extend the contract of `http-engine-tests` and pass:

- `EngineContract`: for every engine. It needs one function: serve a handler, and give a client that calls it.
- `SocketContract`: in addition, for an engine with a real connection between its client and its server.
- `EndpointsContract`: typed endpoints over the engine, end to end.

The shared pieces are in `http/src/Engine.kt`: `requestOrNull` and `Request.target()` for the request line,
`originOrNull` for `Host`, `framing` for H1, `Connection` for the context, `ConnectionFailed` for the network.

Checklist, by rule: one coroutine per exchange that also collects the response (S3); a supervisor (S4); stop in the
order of S2; the context of S7; cancel on a client that goes away (S9); report as S11 says; refuse as S13 says;
a sending that the response holds (C2); hand a response over at its head and go on sending (C3); close on cancel (C4); hold, release or
close a streamed response as C5 says, without a timer; give the client out as `HttpClient(handler)`, which is all
that C6 asks of an engine; the whole-or-stream decision (B1); single collection (B2); checked lengths
(B3); no reading ahead of the collector and no producing ahead of the connection (B4).

## 10. Conformance

Tests are named as behaviours. `EC` is `EngineContract`, `SC` is `SocketContract`, both in
`http-engine-tests/src/EngineContract.kt`. `NS` is `http-netty/test/NettyServerTest.kt`, `FD` is
`http-netty/test/FullDuplexTest.kt`, `FE` is
`http-fetch/test/FetchEngineTest.kt`, `ET` is `http/test/EngineTest.kt`, `MT` is `http/test/MessageTest.kt`,
`OT` is `http/test/OutputTest.kt`, `CT` is `http/test/ClientTest.kt`. The contract runs on Netty (JVM), in a browser against the function, and on
Node, Bun and Deno through `http-fetch-live`. For WASI, [the selected cases](../experiments/wasi-http-tests/src/Main.kt)
run with separate client and server processes on Wasmtime, Spin and `wash dev`. The
[test fixture](../experiments/wasi-http-tests/README.md) shares progress through a
temporary directory so each peer can wait for the other to read a chunk. The bytes
themselves travel over HTTP. The peers cannot share coroutine jobs or exceptions.

Run `python3 scripts/test-interop.py` for the [Netty interoperability suite](../tools/interop/README.md).
It runs h1spec and exercises the packaged server directly and through nginx, Envoy,
HAProxy and Caddy. Each path checks the protocol on both legs, including during idle
recovery and graceful shutdown. Add `--strict` to fail on the documented differences too.

The [stream checks](../http-engine-tests/src/StreamChecks.kt) verify bytes by absolute
offset on upload and download. A change of chunk boundaries is harmless. Duplicating
or reordering whole pieces changes the expected bytes even past 4 GiB. Seeded tests
pause a partially read response and vary the order of producer completion, reader
resumption and cancellation. The HTTP/2 tests keep another stream on the same connection.

The [long transfer test](../http-netty/test/LongStreamTest.kt) uses just over 1 MiB per
body by default. To run the same workload as the independent uring-bench long checks,
use the following command.

```sh
STREAM_GIB=5 ./kotlin test -m http-netty -p jvm --include-classes '*LongStreamTest'
```

This transfers 60 GiB over loopback. Each of HTTP/1.1, HTTP/1.1 over TLS and HTTP/2
over TLS carries two uploads and two downloads on one connection, with and without
a declared length. The test checks the negotiated protocol and lengths at the receiver.

| Rule | Test |
|---|---|
| S1 | every test of the contract starts and stops a server |
| S2 | NS `a server that stops lets the exchange it is in end`, `a request whose body arrives while the server stops is answered`, `a request that waits behind one answered while the server stops is not taken`, `an exchange that outlasts the grace of a stopping server is cancelled`; `http-fetch-live` `a request that arrives while the server stops is answered or not taken` |
| S3 | EC `the stream of a response is collected in the coroutine that called the handler` |
| S4 | EC `a handler that fails is answered with 500 and the server goes on`; FE `a handler that fails ends neither the other exchanges nor the scope it was given` |
| S5 | NS `cancelling the code that started a server reaches its handlers only after grace`; SC `a server refuses a job in its context` |
| S6 | NS `requests that do not wait for their responses are answered in their order`, `a thousand requests in one write are a thousand responses`; EC `requests at the same time are each answered`. HTTP/2: `EngineContract` and `SocketContract` in `NettyHttp2Test`, with the client of the JDK, and `http-netty/test/Http2Test.kt`, frame by frame |
| S7 | EC `a handler that fails is answered with 500 and the server goes on` (the handler of exceptions in `context`), `a handler runs on the dispatcher in the context of its server` |
| S8 | EC `a context that a handler sets covers its call and not the stream of its response` |
| S9 | EC `a client that goes away cancels the handler`, `a client that goes away while its body is unread cancels the handler`, `a stream that its reader leaves is stopped` |
| S10 | not testable: a property of coroutines |
| S11 | EC `a handler that fails is answered with 500 and the server goes on`, `a stream that fails ends the response and the client is told`, `a stream of a response that is not as long as it says ends the response`, `a handler that times out by itself is answered with 500`, `a handler that answers 1xx is answered with 500`; NS `a header value that Netty refuses is answered with 500` |
| S12 | `EndpointsContract`: `a request that cannot be read is told why`, `a body over its limit is refused and the server goes on` |
| 8.4 | `http-netty/test/NettyConfigurationTest.kt`; the options of Node and Deno in `http-fetch-live` |
| S13 | NS `a request that cannot be read is refused before the handler`, `a request of HTTP 1_1 names its host once and the handler is told which`; ET `a target that cannot be read is no request`; NS `a target in the absolute form is read with its own host`; ET `a target in the absolute form is read with its own host`; `http-fetch-live` `a target in the absolute form is read with its own host and any other that is not a path is refused`, on Node and Deno |
| C1 | every test of the contract ends the scope of its client |
| C2 | FD `a request is stopped when its response is all here`; the streamed response: see C6 |
| C3 | SC `a request that is sent slowly is echoed whole`, `a request goes on as its response is read`, `a request whose stream fails before its response fails the call with its exception`, `a request whose stream fails after its response began fails the response with its exception`; FD `a request that is sent slowly over TLS is echoed whole` |
| C4 | EC `a client that goes away cancels the handler`; SC `nobody who listens is a connection that failed`; EC `a stream that fails ends the response and the client is told`; EC `a stream of a request that is not as long as it says fails the call`, `an empty body on a GET or a HEAD is no body`; NS `a body on a GET or a HEAD is sent and arrives`; FE `what fetch cannot send is refused before it is sent` |
| C5 | EC `a stream that its reader leaves is stopped`; SC `a connection is used again for a request after the one it was opened for`; NS `requests after each other go over one connection` |
| C6 | EC `a response that is asked for whole is read to its end`, `a stream that its block does not read is given back when the block ends`, `a stream that is carried out of its block is over`, `a block that is cancelled gives its stream back`; CT `a block that does not read its stream gives it back when it ends`, `a collection that goes on after its block is ended with it`, `a response that a middleware forgets is given back when its call ends`, `a middleware that calls on from a coroutine of its own is told so` |
| C7 | CT `a stream is given to a block and is read inside it`, `an error of the endpoint is raised before the block`, `a response with a stream inside is read in a block too`, `a secured endpoint with a stream takes a block as well`; `EndpointsContract` `a stream of values arrives while it is produced`; OT `the body of a response that is not read is left` |
| B1 | EC `a body of megabytes arrives whole in both directions`, `a body of at most 64 KiB whose length is said arrives whole`, `a form keeps its text separate from the query of the same name`, `bounded and streaming uploads carry the same binary file across engine buffers` |
| B2 | EC `a streamed body is collected once` |
| B3 | NS `a body in chunks and a body that waits for 100 Continue are read`, `a stream to HTTP 1_0 ends where the connection ends`; EC `a stream of a response that is not as long as it says ends the response`, `a stream of a request that is not as long as it says fails the call` |
| B4 | EC `a stream is sent as it is produced`, `a reader that waits holds the writer back`, SC `a multipart file is read before its producer finishes` |
| B5 | EC `every method arrives and a response to HEAD has no body`, `a response of 205 has no content whatever the handler answered`, `a handler that answers 1xx is answered with 500`, `a response of 204 or 304 has no body whatever the handler answered`; NS `a response of 205 is sent without content`, `a request of HTTP 1_0 that asks to keep its connection is told it is kept` |
| B6 | `EndpointsContract` `a body over its limit is refused and the server goes on`; EC `a request body that is collected after its response was sent fails`. NS `what a handler leaves of a request is dropped and the connection goes on`. Past 1 MiB: **no test** (issue 11) |
| B7 | MT, all three tests; EC `a streamed response that is let go of is given back at once` |
| H1 | EC `the headers of the framing are the engine's`; ET `the headers of the framing are the same ones in any case` |
| H2 | EC `a header that is sent twice arrives with both of its values` |
| H3 | EC `a header value of Latin-1 arrives as it was sent` |
| H4 | EC `a CR or an LF or a NUL in a header never makes another header`; NS `a header value that Netty refuses is answered with 500` |
| R1 | ET `an origin is a scheme and a host and a port`, `a text that is not an origin is told what an origin is` |
| R2 | EC `a handler is told where its request was sent`; NS `a request of HTTP 1_1 names its host once and the handler is told which`; ET `the origin of a request that arrived is the scheme of its connection and the host that it named` |
| R3 | SC `a request that says where it goes is sent there and not where its client was told`; NS `a client that was given no origin sends each request where it says and refuses one that does not say`; FE `a request that does not say where it goes is sent to the page or is refused` |
| R4 | ET `a handler that no engine runs has no connection` |
| R5 | SC `a handler can ask who is calling`; FE `a function that a platform calls knows where the request was sent and not who is calling` |
| R6 | FE `a function that a platform calls knows where the request was sent and not who is calling` |
| 8.3, a service binding | FE `a service binding is a fetch for a client` |
| 8.2, decoded responses | FE `a response that the runtime decoded does not say the length and the coding of what was sent` |

## 11. Open points

**Not settled**

- **A response that is handed on.** A proxy wants to answer with the stream of a response that it got from another
  server. Its handler returns before the server engine collects that stream, and the call of the client has ended by
  then (C6), so the stream is over. Today a proxy reads the response whole. Handing it on needs the exchange of the
  server to own the call of the client, and that is not designed.
- **Two checks that are made at run time and could be made by the compiler.** A stream that is carried out of its
  block fails when it is collected, and `client(http)` on an endpoint with a stream inside a larger value fails when
  the client is created (C7). Both are in reach of the FIR checker that this project already has.

**Not built**

- A limit on the Netty client's pool, and a retry of a request that was sent on a connection the server had just
  closed.
- HTTP/3 (issue 23).
- `ctx.waitUntil` and the other lifecycle hooks of a Workers-style platform.
- A native engine, and the Kronos engine.
- Reading `Forwarded` and `X-Forwarded-*` as a middleware (R2).
