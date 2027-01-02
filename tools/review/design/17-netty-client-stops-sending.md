# 17. The Netty client stops sending a request when the response comes first

Found while building TLS (issue 16), on 2026-12-20.

## Problem

`ClientConnection.exchange` (`engines/http-netty/src/Client.kt`) cancels the sending of the request when the head of the
response arrives before the request is all sent: "the server answered before it had the request: it does not want the
rest". A server that answers at once and reads the request as it streams its answer then waits for the rest of a request
that never comes, and the exchange hangs.

```kotlin
// A server that echoes: its answer is the stream of the request.
val echo = nettyServer({ request -> Response(Status.Ok, body = Content(request.body.chunks())) })
val body = Content(flow { emit(first); delay(300); emit(rest) })
http(Request(POST, listOf("x"), body = body)).body.toByteString() // hangs, over http as over https
```

Over plain `http` a body of 64 kB is usually all sent before the head of the answer is back, so the tests passed by
the timing. TLS is slower and loses the race every time; so does a request that is sent slowly, over `http` too.

## What RFC 9112 says

9.5: "A client sending a message body SHOULD monitor the network connection for an error response while it is
transmitting the request. If the client sees a response that indicates the server does not wish to receive the message
body and is closing the connection, the client SHOULD immediately cease transmitting the body and close its side of the
connection." The client stops when the server closes, not when it answers.

## Options

1. **Keep sending.** The request goes on after the response is handed over, until it is all sent, unless the response
   says `Connection: close` or the connection closes. The sending then outlives `exchange`, in the scope of the connection,
   and the connection is free when both the request and the response are done (`release` checks both already). Full
   duplex, as HTTP/1.1 allows.
2. **Hand the response over only when the request is sent**, and read the response meanwhile into memory. No duplex, and
   the memory of an answer that is large.

Option 1 is what RFC 9112 describes and what a streaming echo needs. Its cost is a sending coroutine that the caller of
`exchange` does not wait for: its failure has to reach the response's body, or be dropped once the response is complete.

## Tests

In `EngineContract`: a server that answers with the stream of the request, with a request that is sent slowly. The
other engines (`fetch` on Node, Deno and in a browser) have to be checked as well: a browser's `fetch` sends a stream
only with `duplex: 'half'`.

`TlsContract` reads the request whole before answering: duplex is tested on its own.

## Built (2026-12-20): option 1, keep sending

Simon: "we want to stream back at cost of background job".

- **Netty** (`engines/http-netty/src/Client.kt`): the sending runs in a `Job` of the exchange, in the caller's context but not
  as a child of the call. It is cancelled when the response is all here (`release`), when the collection of its stream
  ends before its end, when the connection ends, when the call fails before the head, and at once when the head says
  `Connection: close` while the request is not all sent. A connection whose request was stopped is closed. A stream of
  the request that fails fails the call, or the collection of the response when the head is already out.
- **`fetch`** (`engines/http-fetch/src/Fetch.kt`) had the same cancel at the head, and the same fix: Node and Deno are full
  duplex. Node's `fetch` sends nothing of a request, its head included, before its body has a first chunk, so a client
  that waits for the head before it sends its first chunk waits for ever there. A browser's `fetch` is half duplex.
- **Tests**: `SocketContract` `a request that is sent slowly is echoed whole` and `a request goes on as its response is
  read` (a piece is sent after the one before came back), on Netty, Node and Deno. `engines/http-netty/test/FullDuplexTest.kt`:
  the same over TLS, a request stopped when its response is all here (with and without `Connection: close`), and a
  request stream that fails after the head. Both duplex tests time out on the code before.
- `docs/engines.md`: C2, C3 and the steps of a call say so; C3 had no test.

## Decided after building (2026-12-20)

**A request stream that fails** fails the call with its own exception, and not with `ConnectionFailed`: it is the
caller's code that failed, and a middleware that retries a network failure would retry a bug. After the head, the
collection of the response fails with it. Simon agreed. `SocketContract` tests both, on Netty, Node and Deno.
On Deno this needed the server to take a request body that breaks off for a client that is gone (S9): Deno fails the
body before it aborts the signal, and the handler's read was reported as its failure.

## The end (2026-12-21): a whole answer before the request is sent

A server that answers `202` at once and goes on reading an upload lost the rest of it: the client stopped when the response was
all here, and closed. Read in the sources of other clients, or measured (`fetch`):

| Client | The rest of the request |
|---|---|
| curl | goes on after a status below 300; stops at 300 and above, unless `CURLOPT_KEEP_SENDING_ON_ERROR` |
| .NET `SocketsHttpHandler` | waited for before the response is handed over, whatever the status |
| OkHttp | all sent before the response is read, unless the body says it is duplex |
| hyper | goes on: the connection is free, or closed, when both sides are done |
| Deno's `fetch` | goes on behind the response, after 202 and 413 (measured) |
| Node's `fetch` (undici) | cut at once: "Response completed before request" (measured, 202 and 413) |
| Go `net/http` | given 50 ms, then cut |

No consensus. Built on Netty: the line of curl, a 2xx (Simon: "the right behavior here"), and a call that returns when the request is sent, so
nothing goes on after it (C2). A block of `exchange` has the response at once, and the call waits after the block (`callWaitsFor` in
`http/src/Client.kt`): a block that feeds its own request would otherwise wait for itself.

The bound is **`lingeringTimeout`**, after `lingering_timeout` of nginx: how long the request may stand still, 30 s by default. It counts a stream that
has nothing to send too, because one that waits for the call to return would never end. The defaults of others, read in their sources:

| | By default | What it bounds |
|---|---|---|
| Apache httpd | 2 s, and 30 s in all | a server that lingers: the client sends nothing |
| nginx `lingering_timeout`, `lingering_time` | 5 s, and 30 s in all | the same |
| OkHttp `writeTimeout` | 10 s | a write that does not move; a body that has nothing to send is not counted |
| Ktor CIO `requestTimeout` | 15 s | the whole call |
| .NET `HttpClient.Timeout` | 100 s | the whole call |
| Go | 50 ms | the rest of the request, in all |
| curl | none | |

None bounds just this, so no consensus. 30 s is longer than the limits on standing still above, on purpose: too short loses a part of an
upload whose source pauses, and too long only holds a call to a server that is broken.

`fetchClient` stops at once, as before. On Node nothing can be done: its `fetch` closes the connection, and does not tell the stream of the request,
so a wait would be for nothing. Deno would go on if the engine let it, and a way to tell the two apart is not worth it yet.

A connection whose request was cut is closed: an HTTP/1.1 connection cannot carry the next request while one is half sent.
