# 52. Accept WebSockets on Node

Use `nodeServer(handler, webSockets = true)` to load the npm package `ws` at
startup. Keep a server that only speaks HTTP free of npm dependencies. Reuse
the same handler, origin checks, message limit and lifetime as Netty. Check
handshake refusals before switching protocols.

For HTTP/1.1 use Node's upgrade event and the WebSocket server in ws. For
HTTP/2 advertise extended CONNECT over TLS, validate the pseudo-headers and
respond with a 200 on that stream (RFC 8441, 3–5). Use the same WebSocket
framing on the tunnel and leave the other streams open. Exercise both
protocols on real sockets, including binary messages, ping and close.

## Use on Node

Install `ws@8.23.4` beside the emitted application or in a parent directory.
Enable the listener on a TLS server to serve both versions on one port.

```kotlin
val app: HttpHandler = { request ->
    if (request.path == ["echo"]) webSocket {
        while (true) send(receive() ?: break)
    } else api(request)
}
nodeServer(app, tls = certificate, webSockets = true)
```

The HTTP handler sees GET on HTTP/1.1 and CONNECT on HTTP/2. Authenticate before
returning `webSocket`. A refusal retains its HTTP status, headers and body. A browser
origin must match the request or be included in the `trusted` set. A client with no
Origin still needs the credentials required by the handler.

Node's [extended CONNECT](https://nodejs.org/api/http2.html#the-extended-connect-protocol)
uses the HTTP/2 stream as a duplex transport. The `ws` package has a public
`handleUpgrade` for HTTP/1.1. For HTTP/2 the [shared adapter](../http-fetch/src/NodeTunnel.kt)
calls its private `setSocket`
to attach that same frame codec to an already negotiated stream. Pin the version
and rerun the live tests before an upgrade. The [HTTP/2 client](55-websocket-clients.md)
also sets the private `_isServer` flag to false to enable client masking.
Use `fetchClient(origin, nodeHttp2WebSockets = true)` for that transport.

## Verify

```sh
./kotlin build -m http-fetch-live
npm install --prefix build/tasks/_http-fetch-live_buildWasmJsAppWasmJsDebug --no-save --ignore-scripts ws@8.23.4
node build/tasks/_http-fetch-live_buildWasmJsAppWasmJsDebug/http-fetch-live.mjs
```

The live program uses Node's own WebSocket client on HTTP/1.1 and writes masked
frames on an HTTP/2 stream. It also checks a normal HTTP request on that session
while the WebSocket is open. An [independent HTTP/2 peer](../http-fetch-live/src/RawSocketPeer.kt)
checks the client's masking and offers unsolicited extensions and subprotocols
to verify that the client refuses both.

Deno 2.9.6 also runs the Node HTTP/2 WebSocket client and server through
`node:http2`. To include this suite alongside the native Deno tests, install
the same `ws` package and run the live program with the additional permissions
for Node compatibility.

```sh
deno run --node-modules-dir=manual --allow-sys --allow-env=NODE_USE_SYSTEM_CA,WS_NO_BUFFER_UTIL --allow-net --allow-read build/tasks/_http-fetch-live_buildWasmJsAppWasmJsDebug/http-fetch-live.mjs --node-http2
```
