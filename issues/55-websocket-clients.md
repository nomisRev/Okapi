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

`receive()` returns a complete text or binary message, or null on normal close.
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

The client's HTTP middleware, typed endpoint credentials, JDK HTTP request
builder and custom Fetch function do not run for WebSockets. Put credentials
on the request where supported. The browser refuses custom headers. Node
needs [ws](52-node-websocket.md) for custom headers and for HTTP/2. For a
browser, the [server](47-websockets.md) checks the Origin by default.

## Verification

[WebSocketContract](../http-engine-tests/src/WebSocketContract.kt) runs over
real connections. The server confirms the method, encoded path and query.
Other cases check message boundaries, UTF-8 byte limits, refusal, cancellation
and failure. [Netty](../http-netty/test/WebSocketClientTest.kt) also checks
SETTINGS, concurrent exchanges and unsolicited extensions. Run the
[live program](../http-fetch-live/src/main.kt) on Node and Deno and the
[local Worker](../experiments/cloudflare-worker/README.md) with a browser.
