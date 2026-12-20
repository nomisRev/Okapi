# 17. The Netty client stops sending a request when the response comes first

Found while building TLS (issue 16), on 2026-12-20.

## Problem

`ClientConnection.exchange` (`http-netty/src/Client.kt`) cancels the sending of the request when the head of the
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

- **Netty** (`http-netty/src/Client.kt`): the sending runs in a `Job` of the exchange, in the caller's context but not
  as a child of the call. It is cancelled when the response is all here (`release`), when the collection of its stream
  ends before its end, when the connection ends, when the call fails before the head, and at once when the head says
  `Connection: close` while the request is not all sent. A connection whose request was stopped is closed. A stream of
  the request that fails fails the call, or the collection of the response when the head is already out.
- **`fetch`** (`http-fetch/src/Fetch.kt`) had the same cancel at the head, and the same fix: Node and Deno are full
  duplex. Node's `fetch` sends nothing of a request, its head included, before its body has a first chunk, so a client
  that waits for the head before it sends its first chunk waits for ever there. A browser's `fetch` is half duplex.
- **Tests**: `SocketContract` `a request that is sent slowly is echoed whole` and `a request goes on as its response is
  read` (a piece is sent after the one before came back), on Netty, Node and Deno. `http-netty/test/FullDuplexTest.kt`:
  the same over TLS, a request stopped when its response is all here (with and without `Connection: close`), and a
  request stream that fails after the head. Both duplex tests time out on the code before.
- `docs/engines.md`: C2, C3 and the steps of a call say so; C3 had no test.

## Decided after building (2026-12-20)

**A request stream that fails** fails the call with its own exception, and not with `ConnectionFailed`: it is the
caller's code that failed, and a middleware that retries a network failure would retry a bug. After the head, the
collection of the response fails with it. Simon agreed. `SocketContract` tests both, on Netty, Node and Deno.
On Deno this needed the server to take a request body that breaks off for a client that is gone (S9): Deno fails the
body before it aborts the signal, and the handler's read was reported as its failure.

**Open, for the timeouts:** a server that answers whole before it has the request, and does not close. The client
stops sending when the response is all here, and closes the connection. RFC 9112, 9.5 stops only when the server
closes, so a server that answers `202` at once and goes on reading an upload loses the rest of it. Keeping sending
until the request is done needs a bound: Netty and Node drop the rest of a body and close, but a server that stops
reading and does not close would hold the call for ever. When the engines have timeouts, the call waits for the
request, bounded by the timeout of sending. Closing the connection after a request that was cut stays either way: an
HTTP/1.1 connection cannot carry the next request while one is half sent.

