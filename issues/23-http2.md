# 23. HTTP/2

**Not started.** Simon on 2026-12-21: "super critical". The server of Netty comes first, then its client, then the Node server. HTTP/3 is later.

## Where it stands

Netty and Node speak HTTP/1.1 only, and over TLS offer nothing else. Deno, and `fetch` where its runtime does it, speak HTTP/2 already.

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

## What has to be built

1. ALPN: `h2` and then `http/1.1`, and the pipeline of the version that was agreed on.
2. A request that is answered and not read: the stream ends with `RST_STREAM` and `NO_ERROR` after the whole response (RFC 9113, 8.1), so that the client keeps it.
3. The headers `x-http2-stream-id` and `x-http2-scheme`, which the codec adds, do not reach the handler.
4. Stopping (S2): `GOAWAY`, and then the streams that are left within `grace`. `Listening.stop` looks for a `ServerConnection` in the connection today.
5. `idleTimeout` is for the connection, and not between the requests of a stream. A stream's channel has no buffer of Netty that says whether a
   response moves, so a client that stops reading has to be seen in another way.
6. Limits: how many streams at once, and what Netty does by itself against a client that opens and cancels them quickly.
7. The rules in `docs/engines.md`: S6 becomes one exchange per stream. `EngineContract` and `SocketContract` run over both versions.

## Decisions for Simon

1. **On by default with TLS?** Suggested: yes, as Ktor, Kestrel and Go. A client that does not offer it gets HTTP/1.1.
2. **Without TLS?** A proxy or a service mesh that ends TLS can speak it to the application, and gRPC needs it there. Suggested: off by default, one parameter turns it on, as in Ktor and Go.
3. **What `pipeline = { … }` configures.** With HTTP/2 a connection has no handler `http`, so `addBefore("http", …)` fails there. Suggested: it is
   called for each pipeline that has `http` in it: that of a connection of HTTP/1.1, and that of each stream of HTTP/2. Then a handler sees the same messages in both.
   Settings of HTTP/2 itself get a block over Netty's `Http2FrameCodecBuilder`.

## The client, after the server

A connection carries many exchanges, so the pool changes: one connection for an origin, and a new one when the streams run out. The end of issue 17 gets
simpler: a server says with `RST_STREAM` that it does not want the rest, and a request that is cut ends its stream and not the connection.
