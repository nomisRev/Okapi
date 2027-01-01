# 23. HTTP/2

**The server of Netty is built** (2026-12-21), **and its client** (2026-12-22), with two clients that delegate: `http-java` and `http-okhttp`,
**and the Node server** (2026-12-22). HTTP/3 is next. Simon on 2026-12-21: "super critical".

## Where it stands

`nettyServer` and `nettyClient` speak HTTP/2 with TLS, and without it when `h2c = true`. `javaClient` and `okHttpClient` speak what the JDK's
client and OkHttp speak, HTTP/2 included. `nodeServer` speaks HTTP/2 with TLS, and HTTP/1.1 only without it. Deno, and `fetch` where its runtime does it, speak HTTP/2 already.

## What others do

Read in the sources on 2026-12-21.

| | HTTP/2 over TLS | Without TLS (h2c) |
|---|---|---|
| Ktor, Netty | on (`enableHttp2`) | off (`enableH2c`) |
| Kestrel | on (`Http1AndHttp2`) | not looked at |
| Go server | on | to be turned on (`UnencryptedHTTP2`) |
| OkHttp, client | on, before HTTP/1.1 | not looked at |
| Spring Boot | off (`server.http2.enabled`) | not looked at |

## The server: a channel for each stream

`Http2FrameCodec` and `Http2MultiplexHandler` give each stream a channel of its own, and `Http2StreamFrameToHttpObjectCodec` makes the
`HttpObject`s of HTTP/1.1 of its frames. So `ServerConnection` can serve a stream as it is: one stream is a connection with one exchange.

Tried on 2026-12-21 with `ServerConnection` unchanged, over TLS, with the clients of the JDK and curl:

| | |
|---|---|
| 20 requests of 300 ms at the same time, one client | all answered after 323 ms |
| a stream of events, HEAD, a handler that fails (500), and a request after it | right |
| an upload of 20 MB, an echo of 5 MB | whole |
| a client that cancels one request | its handler is cancelled, and requests after it are answered |
| **an answer to 20 MB that the handler does not read** | **the client fails: `RST_STREAM`, stream cancelled** |

Not covered by that trial: how much is buffered when a handler or a client is slow (B4), stopping, time limits, and refused requests.

## What was built

`engines/http-netty/src/Http2.kt`, and a `ServerConnection` that knows when it is a stream. The contracts run over HTTP/2 with the client of the JDK
(`NettyHttp2Test`), and `Http2Test` speaks frames.

1. ALPN: `h2` and then `http/1.1`. Without TLS the preface tells the versions apart.
2. What is left of a request that is answered is dropped, up to 1 MiB, and then the stream ends with `RST_STREAM` and `NO_ERROR` (RFC 9113, 8.1).
3. The headers that Netty's codec adds do not reach the handler.
4. Stopping: `GOAWAY`, and then the streams that are left within `grace`.
5. `idleTimeout` closes a connection that has no stream, and ends a stream whose client stopped. One timer for each connection looks at its streams.
6. A window of 512 KiB for a stream, from which Netty makes that of the connection. 100 streams at once is Netty's own default. Against a client that opens and cancels streams quickly Netty has limits of its own.

### What came up

- **A reset that is sent too soon can cost the connection.** Netty answers each `DATA` frame that arrives for a stream that was reset with an error of that
  stream, where RFC 9113, 5.1 says to ignore it, and ends a connection at more than 200 of those in 30 seconds. A test with 300 uploads that were
  answered at once lost its connection. So the rest is dropped first.
  That was not enough over 1 MiB: 400 uploads of 3 MB that nobody read took 8 connections, and one call failed. So past 1 MiB the server allows the client no
  more, and resets the stream when the client has sent all it was allowed to: then nothing is on its way.
- **Two faults that HTTP/1.1 had too**, and hid better: a request body could be read after the response was sent when all of it had arrived (B6), and
  stopping could fail with `NoSuchElementException` as the last connection closed.
- The JDK's client gives a response when its request is all sent, so full duplex is tested with frames.
- **A review by another model found seven faults**, each shown by a test in `Http2Test` that failed before its fix:
  1. A request refused with 400 was reset at once, so eight refused uploads ended their connection: the rest of it is now dropped as above.
  2. `idleTimeout` closed a stream whose last frame waited for the client, and that close said nothing and kept it: now `RST_STREAM` with `CANCEL`.
  3. HTTP/1.1 on a port with h2c was told 408 between two requests: the end of the read that chose the version came twice.
  4. A client that read nothing of its connection kept a stream whose head waited behind another: the connection now watches what it has to write,
     as one of HTTP/1.1 does, and is closed when that does not move for `idleTimeout`.
  5. A client's `RST_STREAM` was answered with one (RFC 9113, 5.4.2).
  6. A connection that ended did not cancel a handler whose upload waited unread past what is read ahead.
  7. A reader that is slow but goes on loses its stream when it takes longer than `idleTimeout` for a piece of 16 KiB: said in the KDoc, and not changed.

### How much a client can send before it is read

Defaults, read in the sources on 2026-12-21.

| | Connection | Stream |
|---|---|---|
| Go, Armeria, hyper | 1 MiB | 1 MiB |
| gRPC for Java, on Netty | 1 MiB, and more as it measures the network | the same |
| Kestrel | 1 MiB | 768 KiB |
| Jetty | 1 MiB | 512 KiB |
| Vert.x, main branch | 16 MiB | 1 MiB |
| nginx | the most that there is | not looked at |
| Tomcat, Undertow | 64 KiB | 64 KiB |
| Reactor Netty, Ktor | no default of their own in the files that were read, so Netty's 64 KiB | the same |
| **`nettyServer`** | **960 KiB, which Netty makes of that of a stream** | **512 KiB** |

Simon on 2026-12-21, on 512 KiB instead of Netty's 64: "Sure". Measured with the client of the JDK over TLS, one upload of 8 MB through a proxy that adds 25 ms each way:

| | 50 ms | no delay |
|---|---|---|
| HTTP/1.1 | 105 MB/s: the proxy takes all at once, so this is no real network | 911 MB/s |
| HTTP/2, 64 KiB for a stream | 0.6 MB/s | 393 MB/s |
| HTTP/2, 512 KiB | 8.3 MB/s | 977 MB/s |
| HTTP/2, 1 MiB | 16.7 MB/s | 1156 MB/s |

What the server took of 40 uploads that no handler reads, on one connection: 3.3 MiB with 64 KiB, 2.2 MiB with 512 KiB, 3.2 MiB with 1 MiB. It is more than the
window of the connection because the server reads some of each request ahead, and Netty lets the client send more for that. What the client itself buffers is in these
numbers too. 1 MiB for a stream is faster, and makes the connection's almost 2 MiB. A window of our own for the connection is gone: Netty
widens it when that of a stream is set, so that one stream cannot use it up.

What the server holds for uploads that no handler reads, with an allocator that does not pool: 200 of them on 50 connections, 4 to a connection.

| Window of a stream | In all | For a connection |
|---|---|---|
| 64 KiB, Netty's and Ktor's | 3 MiB | 64 KiB |
| 512 KiB, ours | 78 MiB | 1.6 MiB |
| 1 MiB | 177 MiB | 3.6 MiB |

It is held only while a handler does not read, and it is the price of the speed above. More than the window of the connection is held because the server reads
64 KiB of each request ahead, and Netty lets the client send more for that. Without that reading ahead it was more still, 480 KiB an upload in place of 400:
what Netty keeps of an unread frame seems to cost more than the copy that the server makes. Not looked into.

Ktor sets no setting of HTTP/2 (`Http2MultiplexCodecBuilder.forServer(handler).build()`), so it has Netty's 64 KiB, and no option was found that changes it.

### h2spec

`engines/http-netty/test/H2specTest.kt` runs h2spec 2.6.0 in Docker with Testcontainers, over h2c and over TLS: 146 checks, 6 fail over TLS and 7 over h2c, the
same each run. Five of them Netty leaves out of its own run of h2spec (`testsuite-http2/pom.xml`): HEADERS on a half closed or closed stream, a stream
number lower than the one before it, and a request without `:scheme`. One is Netty's code in a GOAWAY that is otherwise right (6.9.1). Over h2c a
connection that does not begin with the preface is one of HTTP/1.1, and not an error (3.5). A request without `:method` failed too, by waiting until
the idle timeout: Netty takes its head for trailers. It is now ended with PROTOCOL_ERROR.

### Not built

- `Upgrade: h2c`, which RFC 9113, 3.1 has taken back, and server push, which browsers have removed.
- WebSocket over HTTP/2 (RFC 8441).

## Decisions

Simon on 2026-12-21, all three as suggested:

1. **On by default with TLS**, as in Ktor, Kestrel and Go. `http2 = null` turns it off.
2. **Without TLS off by default**, and `h2c = true` turns it on, as in Ktor and Go.
3. **`pipeline = { … }` is called for each pipeline that has `http` in it**: that of a connection of HTTP/1.1, and that of each stream of HTTP/2. The settings of
   HTTP/2 are a block over Netty's `Http2FrameCodecBuilder`.

Later that day: the names `http2` and `h2c` are fine; the number of streams is left to Netty; and a dispatcher for every request is not what we want,
because it costs throughput: a handler moves the call that blocks. The windows are compared above.

## The client, after the server

A connection carries many exchanges, so the pool changes: one connection for an origin, and a new one when the streams run out. The end of issue 17 gets
simpler: a server says with `RST_STREAM` that it does not want the rest, and a request that is cut ends its stream and not the connection.

Simon on 2026-12-22, "Yes" to all four: on by default over TLS; `http2 = { }` and `h2c = true` as on the server; one connection for an origin and
another only when its streams run out; a window of 512 KiB for a stream.

### What was built

- Over TLS the client offers `h2` and `http/1.1` with ALPN, and the server chooses. The handlers of the version are added in the handshake, by Netty's
  `ApplicationProtocolNegotiationHandler`, which holds what arrives until then: a server sends its SETTINGS at once.
- A connection of HTTP/2 is `Http2FrameCodec` and `Http2MultiplexHandler`, and each request opens a stream with `Http2StreamChannelBootstrap`. A stream
  is served by the `ClientConnection` of HTTP/1.1, which has one exchange then, as `ServerConnection` does on the server.
- The pool: for an origin the connections of HTTP/2 that have a stream to spare are used first. The server's `SETTINGS_MAX_CONCURRENT_STREAMS` says
  how many; until it is known, 100 (RFC 9113, 6.5.2). A `GOAWAY` takes a connection out of the pool, and its streams go on.
- Requests at once to an origin without a connection make one each, as OkHttp and the JDK do. Simon on 2026-12-22, after the comparison below:
  "Remove it, and lets just do clean wrapping". A wait for the first connection was built, and taken out.
- Push is turned off (`SETTINGS_ENABLE_PUSH` 0, RFC 9113, 8.4).
- Tests: the shared contract over TLS (`NettyClientHttp2Test`) and h2c (`NettyClientH2cTest`), and `Http2ClientTest` for the connections.

### Other clients: the first connection, and the streams before SETTINGS

Read in their sources on 2026-12-22 (Go master and x/net, OkHttp, the JDK, curl, hyper-util, Reactor Netty, Armeria, Vert.x 5, gRPC-Java).

| Client | Requests at once to a new origin | Remembers HTTP/1.1 | Streams before SETTINGS | Streams run out |
|---|---|---|---|---|
| Go 1.26 `net/http` | a connection each, the extra closed | no | 100 | new connection |
| Go master pool, x/net `http2` | wait for one | while the pool entry lives | 100 | new connection, or queue if strict |
| OkHttp | a connection each, the extra closed | no | unlimited | new connection |
| JDK `HttpClient` | a connection each, one kept | yes, forever | unlimited | the request fails |
| curl | wait for one only with `PIPEWAIT` | while an HTTP/1.1 connection lives | 100 | new connection |
| hyper-util | a connection each, the losers cancelled | no | 100 | queue on the one connection |
| Reactor Netty | a connection each, by default | no | unlimited | new connection, then queue |
| Armeria | wait for one | yes, an LRU of 65,536 | waits for SETTINGS | new connection |
| Vert.x 5 | wait for one | no | waits for SETTINGS | queue, 1 connection |
| gRPC-Java | wait for one | no HTTP/1.1 | waits for SETTINGS | buffer on the one connection |
| **typed-http** | a connection each, all kept | no | 100 | new connection |

Go hands the failure of the first connection to those that waited for it: without that, twenty requests to a host that is down would wait for
twenty connects one after the other.

A request that the server did not process is sent once more, on another stream or connection (RFC 9113, 8.7): one refused with `REFUSED_STREAM`,
one after the last stream of a `GOAWAY`, and one whose head was never written. A body that is a stream is sent again only if none of it went. Once:
a server that refuses it twice is not asked a third time, and the request fails with what the server said.

## Clients that delegate (2026-12-22)

Simon: "I am currently in favor of just delegating, and not building extra logic around it unless really necessary." Spring, Ktor and http4k all
hand the pool to a client library. Two modules do that, and add only what the contract asks (`docs/engines.md`):

- `http-java`: `javaClient`, over the JDK's `HttpClient`, configured with its own builders. Half duplex, over HTTP/1.1 and HTTP/2. Over HTTP/1.1
  the JDK writes a header as US-ASCII and a tab as a space: its tests say so (H3).
- `http-okhttp`: `okHttpClient`, over OkHttp 5, the most used client of the JVM. `blocking` says where OkHttp's reads block, `Dispatchers.IO`
  unless it is given another, as Ktor's engine dispatcher is. `duplex = true` sends a stream in full duplex, which OkHttp does over HTTP/2 only.
  OkHttp refuses a header value beyond ASCII, and follows redirects unless it is told not to.
- In both, the stream of a request is read in the context of its call, and not on a thread of the client: a contract test holds every engine to it.
  The JDK's `asPublisher()` read it on `Dispatchers.Unconfined`, and OkHttp's body in a `runBlocking` of its own.

What came up on the way, each in its own commit:

- **Exceptions in two families.** An `IOException` (`kotlinx.io.IOException`, `java.io.IOException` on the JVM) is the network's or the peer's:
  `ConnectionFailed`, and `LengthMismatch` for a stream that lies about its length, as in OkHttp and the JDK. An `IllegalStateException` is a
  mistake of the caller: `StreamConsumed` and `StreamOver`. A `CancellationException` is an `IllegalStateException`, so the contract asserts these
  types and not their base. A line over its limit stays an `IllegalArgumentException`: it is internal, and turned into a refusal of the body.
- **A 304 says no `Content-Length`** (RFC 9110, 8.6 and 15.4.5): the Netty server said `0` for every 304 of a typed endpoint. OkHttp read a body
  after such a 304 over HTTP/1.1, as Ktor's client did until 3.6.3 (KTOR-9936): `tools/review/upstream-issues/okhttp/README.md`, not filed.

## The Node server (2026-12-22)

Simon: "this sounds to just 'wrap' and follow node defaults which is what we want". With TLS `nodeServer` is a server of `node:http2` with
`allowHTTP1`, which hands a connection of HTTP/1.1 to `node:http`; `http2 = false` makes it one of `node:https` again. Without TLS it speaks
HTTP/1.1 only: Node's server of HTTP/2 without TLS takes no other version, so h2c would turn away every client of HTTP/1.1.

- **Node's limits.** Read in Node 22.22's source: under `allowHTTP1` the server tracks slow connections of HTTP/1.1, but takes `headersTimeout`,
  `requestTimeout` and `connectionsCheckingInterval` from its properties and not from its options, and has no `keepAliveTimeout`, so an idle
  connection was never closed. `nodeServer` sets them from `options`, and `keepAliveTimeout` to `node:http`'s 5 s. Over HTTP/2 Node has none of
  them; the idle `timeout` of a session is off, as Node has it. A probe that first seemed to show the limits gone was too short, and set them as options.
- **What the listener does differently for a stream:** no pseudo-headers among the fields, `:authority` for the host, a body when the `HEADERS`
  do not end the stream, no `Connection`, and a response that fails after its head resets its stream with `INTERNAL_ERROR`: with `NO_ERROR`, the
  client took a short body for a whole one. A server that stops closes its sessions with `GOAWAY`.
- **Tests.** Node's `fetch` speaks HTTP/1.1 only, so the live suite has a `fetch` of its own over `node:http2`, and runs the whole socket contract
  with it as well, full duplex included. A test holds a client of HTTP/1.1 over TLS to Node's limits: a 408, the close between requests, and its 5 s.
