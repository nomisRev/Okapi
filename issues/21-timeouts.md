# 21. Timeouts in the engines

**Built on 2026-12-21.** Simon asked why the types of Netty were not exposed: "following engine default sounds safe but fully engine
configuration should be possible". So option 1 below, first with both off, as Netty is. After the comparison below Simon chose
**`idleTimeout` on by default, 75 s**, and the name `headersTimeout`, which stays off. With it:

- `nettyServer` and `nettyClient` take `bootstrap`, `ssl`, `decoder` and `pipeline`, blocks over Netty's own types.
- `nodeServer` takes `options` and `configure`, `denoServer` takes `options`: plain JavaScript objects.
- The rule, in `docs/engines.md` 8.4: the platform's types and defaults, and a parameter of our own only for what the platform cannot do correctly.

Client certificates came with `ssl`. The end of issue 17 is still open, at the end of this page.

## Problem

A client that opens a connection to `nettyServer` and then does nothing holds it for as long as it likes. Measured on
2026-12-21; each connection was watched for 40 s (Netty) or 45 s (Deno):

| The client | `nettyServer` | Deno 2.9.6 | Node 22, its defaults |
|---|---|---|---|
| sends nothing | stays open | stays open | `408` after 60 s |
| sends half a head | stays open | stays open | `408` after 60 s |
| sends half a body | stays open | stays open | `408` after 300 s |
| is idle after a response | stays open | stays open | closed after 5 to 6 s |
| stops reading a response | not measured; no limit in the code | not measured | no limit (20 s measured) |

Node's times are its documented settings (`headersTimeout`, `requestTimeout`, `keepAliveTimeout`). What each one does was
measured with shorter values. Node checks every 30 s, so a `408` can come up to 30 s later.

Node's `requestTimeout` is for the whole request, and not for a pause: an upload that kept moving was cut with `408` too. So
**`nodeServer` cuts any upload that takes longer than 5 minutes** today, and `docs/engines.md` 8.1 says "none built".

`Deno.serve` has no option for any of these.

## What others do

Read in their sources (local checkouts), but Node's.

| Server | Head | Idle between requests | Body | Response that is not read |
|---|---|---|---|---|
| Ktor, Netty | none by itself | 45 s without a byte, when no call runs | off (`requestReadTimeoutSeconds`) | 10 s without progress |
| Ktor, CIO | | 45 s | | |
| http4k, Netty | none | none | none | none |
| Reactor Netty (Spring WebFlux) | | none | none (`readTimeout`) | |
| http4s, Ember | 5 s | 60 s | | |
| Go `net/http` | none | none | none | none |
| Kestrel (ASP.NET Core) | 30 s | 130 s | at least 240 bytes/s, after 5 s | at least 240 bytes/s, after 5 s |
| Node | 60 s | 5 s | 300 s for the whole request | none |

An empty cell was not looked up. None of them limits by default how long a handler takes, as far as was read.

## Is there a consensus?

A second, wider look on 2026-12-21, for the choices that were made here. Read in the sources: local checkouts of Ktor, http4k, http4s,
hyper, axum and ASP.NET Core, and the main branch of the others (Vert.x 4.x, Jetty 12.0, Micronaut 4.8, Spring Boot 3.5.0).

| Server | Idle, by default | What its idle limit counts | Head, by default |
|---|---|---|---|
| Ktor, Netty | 45 s | no bytes, and no call that runs | no setting; `requestReadTimeoutSeconds` is for bytes, and off |
| Tomcat | 60 s; 20 s in its `server.xml` | between requests | the same time, but for each read |
| Jetty 12 | 30 s | no byte in either direction | no setting |
| Undertow | 60 s | between requests | off (`REQUEST_PARSE_TIMEOUT`) |
| Micronaut, Netty | 5 min | no reads or writes | no setting |
| Helidon | 5 min | no traffic | no setting |
| Armeria, Netty | 15 s | between requests | no setting; 10 s for a whole exchange |
| Pekko HTTP | 60 s | no byte in either direction | no setting; 20 s for the handler |
| http4s, Ember | 60 s | each read and each write | 5 s |
| Kestrel | 130 s | between requests | 30 s |
| Node | 5 s; 65 s in the alpha of 27 | between requests | 60 s |
| nginx | 75 s | between requests | 60 s |
| Caddy | 5 min | between requests | 60 s |
| Go `net/http` | off | between requests | off |
| Reactor Netty | off | between requests | no setting |
| Vert.x | off | no data received or sent | no setting |
| http4k, Netty | no setting | | no setting |
| hyper | no setting | | 30 s, but only with a timer, and `axum::serve` sets none |
| Deno | no setting | | no setting |

- **A limit on an idle connection, on by default: yes, 13 of 19.** The 6 without one are mostly libraries to build a server
  with. Of those on Netty, Ktor, Micronaut and Armeria have one, and Reactor Netty, Vert.x and http4k do not. **No consensus on how long**: 5 s to 5 min, most from 30 to 75 s.
- **A limit on the head, on by default: no.** Where there is a setting it is mostly on: 5 to 60 s. Go says in its documentation what
  this library does too: it starts anew for each request, at its first bytes.
- **Its name: `header`, not `head`.** `headersTimeout` (Node), `RequestHeadersTimeout` (Kestrel), `ReadHeaderTimeout` (Go, Caddy),
  `requestHeaderReceiveTimeout` (Ember), `client_header_timeout` (nginx), `header_read_timeout` (hyper).
- **`idleTimeout` is the usual name, with two meanings**: between requests only, or no byte at all. The one here is a third: the client does
  nothing while it is its turn. It covers the first, and does not cut a slow handler or a quiet stream as the second can.
- **408 for a late head: no.** Node and Kestrel send it. Go, hyper, nginx and Ember only close; nginx writes 408 in its log.
- **A least rate of bytes: rare.** Kestrel has one by default; Jetty and Caddy have it as an option.
- **Access to the types of Netty: yes.** Ktor (`configureBootstrap`, `httpServerCodec`, `channelPipelineConfig`), Armeria
  (`childChannelPipelineCustomizer`, `tlsCustomizer`) and Reactor Netty (`childOption`, `secure`). No common names. Ktor has no such block for TLS.
  Armeria warns that its customizer can cause a "complete breakdown", which is what the KDoc here is precise about.
- **TLS that is configured without a certificate: made impossible, or refused.** Reactor Netty has it only inside `secure`. Ktor refuses HTTP/3
  without a TLS connector, and Armeria a port of HTTPS without TLS, both at the start. So does `ssl` without `tls` here.

### Spring Boot

Read at 4.2.1, with the versions it brings. **It sets no timeout of its own**: each property is `null` until it is given, and then the default of
the server holds. So it depends on the starter:

| Server in Spring Boot | Idle, by default | Property |
|---|---|---|
| Tomcat 11.0.30, the one of Spring MVC | 60 s, and 60 s for each read of a head | `server.tomcat.keep-alive-timeout`, else `server.tomcat.connection-timeout` |
| Jetty 12.1.16 | 30 s | `server.jetty.connection-idle-timeout` |
| Reactor Netty, the one of WebFlux | **none**: "an infinite timeout is used" | `server.netty.idle-timeout` |

`server.netty.connection-timeout` is not one for a slow client: it sets `CONNECT_TIMEOUT_MILLIS`. Spring Boot 4 has no module for Undertow.
So most applications of Spring Boot have a limit, and those on Netty do not.

### What came of it

`idleTimeout` is 75 s by default, and `headTimeout` became `headersTimeout`. That one stays off: there is no consensus for it.

## The parts that need nothing from an engine

- **A handler that takes too long**: `withTimeout` in the handler or in a middleware. The engine answers 500 (S11).
- **A client call that takes too long**: `withTimeout` around the call. Cancelling it ends the exchange (C4).
- **Connecting**: Netty has its own limits, 30 s for the connection and 10 s for the TLS handshake.

## Options for `nettyServer`

What must not be cut in any of them: a handler that is slow, and a stream of events that is quiet. There the server owes the
next byte, and not the client.

1. **Two durations, on by default.**

   ```kotlin
   nettyServer(routes(…), port = 8080, headersTimeout = 30.seconds, idleTimeout = 75.seconds)
   ```

   `headersTimeout`: the head of a request is all here this long after its first byte, or after the connection opened. Otherwise
   `408` (RFC 9110, 15.5.9) and the connection is closed.
   `idleTimeout`: how long the server waits for a client that does nothing: between two requests, for the next bytes of a
   body that the handler reads, and for a client to take the bytes of a response. `Duration.INFINITE` turns either off.
2. **`idleTimeout` alone.** One number less. A client that sends one byte of a head every minute still holds its connection.
3. **None by default**, as Go, http4k and Reactor Netty: a proxy in front has the limits.

Not covered by option 1: a client that sends a body, or takes a response, a few bytes at a time. Kestrel's least rate is for that.

30 s is Kestrel's. 75 s is above the 60 s after which a load balancer often drops an idle connection (AWS ALB's default): a
server that closes first can close as the balancer sends the next request.

## Node and Deno

- **Node** keeps its own limits: they are the engine's. `docs/engines.md` 8.1 has to say them, the 5 minutes for an upload first.
- **Deno** has nothing to set, so it says that a server on the open internet needs a proxy in front.

## Later: the end of issue 17 (built 2026-12-21, `lingeringTimeout`)

A client that has a whole answer stops sending its request, and closes. To go on, as RFC 9112, 9.5 has it, it needs a bound. It is
a change of its own, after the server.
