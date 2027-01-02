# 55. WebSocket clients and engine coverage

Open a socket for the duration of a suspending block. Give the client a GET
with an empty body and the same path segments, query and optional origin as
an HTTP request. The client uses its own origin when the request omits one.

```kotlin
val answer = client.webSocket(Request(Method.GET, ["echo"])) {
    send(WebSocketMessage.Text("hello"))
    receive()
}
```

`receive()` returns a complete text or binary message. The session supplies
`Raise<SocketEnd>`. The client receives `SocketResult.Value(message)` or the
end of the connection. See [WebSocket lifetime](../../../docs/engines.md#websocket-lifetime)
for `read()`, `incoming` and nullable messages.

The default incoming limit is 65,536 bytes per message on each side. Set
`maxMessageBytes` on the client call or on the server's `webSocket`. OkHttp and
the Web API deliver whole messages, so the limit there applies after reassembly.
The Web API has no read demand signal. Its adapter closes a connection with
more than 64 unread messages.

An engine rejects a failed handshake before calling the block. The socket
closes when the block ends, including failure and cancellation. An escaped
socket raises `StreamOver`. An HTTP-only client fails before trying the network.

## Where a socket can be opened

| Runtime | Client | Server | HTTP/2 WebSocket |
|---|---|---|---|
| Netty | `nettyClient` | `nettyServer` | TLS with ALPN or prior knowledge with `h2c = true` |
| JDK | `javaClient` | — | HTTP/1.1 handshake even with TLS |
| OkHttp | `okHttpClient` | — | HTTP/1.1 handshake even with TLS |
| Node | `fetchClient` | `nodeServer(app, webSockets = true)` | Opt into `nodeHttp2WebSockets = true` on the client and supply TLS on the server |
| Deno | `fetchClient` | `denoServer` | Use the Node row on Deno's Node compatibility layer for HTTP/2 |
| Browser | `fetchClient` | — | The browser chooses. Chromium used CONNECT with a Netty TLS server |
| Cloudflare Workers | — | `fetchHandler` | The runtime supplies the upgrade through `WebSocketPair` |

On HTTP/1.1 the server receives a GET with Upgrade. On HTTP/2 the client
waits for the peer to advertise extended CONNECT and the handler receives
CONNECT on the same path. Netty shares a connection with concurrent HTTP
requests. If the negotiated HTTP/2 peer lacks the setting, the handshake
fails. Configure `nettyClient(origin, http2 = null)` to use HTTP/1.1 for
such a peer. The Node adapter opens a session for the socket.

## Typed paths and credentials

```kotlin
val bearer = Security.bearer()
val room = WebSocketEndpoint("rooms" / Path.int("id")).secured(bearer)
val auth = Authentication(bearer) { token -> if (token == "abc") "Ada" else raise(Unit) }
val app = routes(room.server(auth) { name, id -> send(WebSocketMessage.Text("$name in $id")) })

val greeting = room.client(client.with(bearer) { "abc" }, 7) { receive() }
```

The same declaration registers GET and CONNECT. Authentication, route middleware
and the server's [Origin check](47-websockets.md) run before the session opens.
The default refusal is 401. Pass an error output to `WebSocketEndpoint` to reuse
an authentication with its own errors. A refused client handshake fails before
the session block runs.

Typed calls use the client's configured origin and ask only for the declared
credential. When OAuth specifies an API origin, a different destination fails
before token acquisition. The provider can renew an expired bearer token before
connection. HTTP retries, response middleware, the JDK request builder and
custom Fetch functions stay outside the handshake. A custom `sending` policy
supplies a `WebSocketCredential` through its `handshake` provider. Existing
custom providers change `handshake = { token() }` to
`handshake = { WebSocketCredential(token()) }` for a plain credential.

The raw `client.webSocket(request)` call still uses only the supplied headers.
Browsers reject custom headers. Node needs [ws](52-node-websocket.md) for
custom headers and HTTP/2.

## DPoP at the handshake

| Client | Signed handshakes | Configuration |
|---|---|---|
| Netty | GET and CONNECT | Signs after negotiation, including HTTP/1.1 fallback on TLS |
| OkHttp | GET | Use a client without application interceptors. The request hook must preserve the method, URL, authority and prepared headers |
| Node and Deno | GET and CONNECT | Install `ws@8.23.4`. For CONNECT set `nodeHttp2WebSockets = true` |
| JDK and browser | None | Refuse a bound call before signing |

On HTTP/2 the client waits for the peer to enable extended CONNECT. A signed
OkHttp call disables automatic redirects, retries, authenticators and response
caching. The [JDK can repeat a GET](../upstream-issues/openjdk/1-websocket-repeat/ISSUE.md)
after the peer receives the proof and closes without replying. A browser
cannot set the proof headers. The [native Deno constructor can reuse a GET
proof for CONNECT](../upstream-issues/deno/1-websocket-repeats-refused-get-as-connect/ISSUE.md).
Signed Deno calls therefore use the Node compatibility layer for both methods.
Ordinary Deno sockets can still use the native constructor without `ws`.

Use `client.with(security, tokens)` so OAuth can distinguish a bound token
from an unbound bearer token. Register bound tokens directly with a bearer,
OAuth 2 or DPoP security. A DPoP endpoint accepts an unbound token only
when declared with `orBearer = true`. A raw string has no token type.

For example, given an `OAuthClient` named `app` configured with the DPoP signing
key and a token endpoint, the same client call works on both protocols.

```kotlin
val origin = "https://api.example.com"
val security = Security.oauth2(clientCredentials("https://id.example.com/token"))
    .protectedResource(origin).dpop()
val room = WebSocketEndpoint("rooms" / Path.int("id")).secured(security, "read")
val tokens = app.clientCredentialsTokens(scopes = ["read"])

resourceScope {
    val client = nettyClient(origin).with(security, tokens)
    room.client(client, 7) { receive() }
}
```

Use TLS for access tokens. The h2c test runs on loopback with a test token.

Consider `wss://api.example.com/rooms/7?view=compact`. The client signs the
HTTP request that opens the session. The method depends on the transport.

| Transport | `htm` | `htu` |
|---|---|---|
| HTTP/1.1 Upgrade | `GET` | `https://api.example.com/rooms/7` |
| HTTP/2 extended CONNECT | `CONNECT` | `https://api.example.com/rooms/7` |

Both use the HTTP target without query or fragment and bind the proof to
the access token ([RFC 9449, 4.2](https://www.rfc-editor.org/rfc/rfc9449.html#section-4.2)).
The signature covers the handshake only. A proxy that changes CONNECT to GET
changes the method the verifier sees. Verify the proof where the original
method and public target are available.

### Nonce challenges

The HTTP and WebSocket clients share the API nonce for an origin. The token
issuer has a separate nonce even when it shares that origin. The client
recognizes a challenge like this one ([RFC 9449, 9](https://www.rfc-editor.org/rfc/rfc9449.html#section-9)).

```http
HTTP/1.1 401 Unauthorized
WWW-Authenticate: DPoP error="use_dpop_nonce"
DPoP-Nonce: new-value
```

The engine releases the refused exchange. The client tries once more
with the same token and a fresh proof for the new handshake. It uses the
nonce from that challenge even if another call updates the cache. HTTP/2
uses a new stream. Netty can keep the same connection. Node and Deno open a
new HTTP/2 session. The session block only
runs after acceptance. A 101 or successful CONNECT can supply the nonce for
the next call.

An unrelated 401, an invalid or repeated nonce field, or a second refusal
ends the call. Catch `WebSocketRefused` to inspect `status` and `headers`.
The socket client never renews a token in response to a refusal.

To require a nonce on the server, configure the named API once and reuse
the same security value for HTTP and WebSocket routes.

```kotlin
val security = oauth.dpop(nonces = DPoPNonces.inMemory())
```

The server checks the proof before opening a GET or extended CONNECT. A
challenge consumes the proof ID. Several distinct proofs can use the same
nonce concurrently. See [server configuration](../../../docs/oauth.md#tokens-that-are-bound-to-a-key-rfc-9449-dpop)
for rotation and multi-instance deployment, and the [five-phase review](57-websocket-dpop-review.md)
for engine capabilities.

## Verification

[WebSocketContract](../../../engines/http-engine-tests/src@webSockets/WebSocketContract.kt) runs over
real connections. The server confirms the method, encoded path and query.
The [proof tests](../../../engines/http-engine-tests/src@webSockets/WebSocketProof.kt) check signatures,
freshness, nonce rotation, retry limits and redirects across client engines.
Other cases check message boundaries, UTF-8 byte limits, refusal, cancellation
and failure. [Netty](../../../engines/http-netty/test/WebSocketClientTest.kt) also checks
SETTINGS, concurrent exchanges and unsolicited extensions. The [Netty DPoP
tests](../../../engines/http-netty/test/NettyWebSocketDPoPTest.kt) check the negotiated
method, fresh proofs, rejection of a token presented with the wrong key,
nonce rotation on success and the retry limit over HTTP/1.1 with TLS,
HTTP/2 with TLS and h2c. Run the
[live program](../../../engines/live/http-fetch-live/src/main.kt) on Node and Deno and the
[local Worker](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/cloudflare-worker/README.md) with a browser.
