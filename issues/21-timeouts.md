# 21. Timeouts in the engines

**Built on 2026-12-21.** Simon asked why the types of Netty were not exposed: "following engine default sounds safe but fully engine
configuration should be possible". So option 1 below, but **off by default**, as Netty is, and with it:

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

## The parts that need nothing from an engine

- **A handler that takes too long**: `withTimeout` in the handler or in a middleware. The engine answers 500 (S11).
- **A client call that takes too long**: `withTimeout` around the call. Cancelling it ends the exchange (C4).
- **Connecting**: Netty has its own limits, 30 s for the connection and 10 s for the TLS handshake.

## Options for `nettyServer`

What must not be cut in any of them: a handler that is slow, and a stream of events that is quiet. There the server owes the
next byte, and not the client.

1. **Two durations, on by default.**

   ```kotlin
   nettyServer(routes(…), port = 8080, headTimeout = 30.seconds, idleTimeout = 75.seconds)
   ```

   `headTimeout`: the head of a request is all here this long after its first byte, or after the connection opened. Otherwise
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

## Later: the end of issue 17

A client that has a whole answer stops sending its request, and closes. To go on, as RFC 9112, 9.5 has it, it needs a bound. It is
a change of its own, after the server.
