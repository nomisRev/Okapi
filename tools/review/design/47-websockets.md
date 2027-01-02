# 47. WebSocket connections

Let an HTTP handler check the path and authenticate before accepting an upgrade.
The application sees whole text or binary messages. Give each connection a suspending
block, bounded input and a lifetime inside the serving scope. Reject a foreign
browser origin by default. Start with HTTP/1.1 on Netty, using its RFC 6455 handshake,
frame codecs and aggregation. Test with an independent JDK client on a real port.
See [HTTP/2 extended CONNECT](53-http2-websockets.md) and [Node](52-node-websocket.md) for the other transports.

## Where RSocket fits

An optional adapter could implement `RSocketSequentialConnection` from
`tools/review/research-frameworks/rsocket-kotlin/rsocket-core/src/commonMain/kotlin/io/rsocket/kotlin/transport/RSocketConnection.kt`.
The server plugin in `ktor-plugins/ktor-server-rsocket/src/commonMain/kotlin/io/rsocket/kotlin/ktor/server/Routing.kt`
accepts a WebSocket first. In `rsocket-transports/ktor-websocket-internal/src/commonMain/kotlin/io/rsocket/kotlin/transport/ktor/websocket/internal/KtorWebSocketConnection.kt`
a binary message carries one frame and control traffic has priority. The
[transport table](https://rsocket.io/about/protocol/) omits the TCP length prefix
for WebSocket. Keep that protocol, its setup, demand, cancellation and multiplexing
in rsocket-kotlin. Before adding a dependency, prove a request stream and cancellation
against an independent peer and check the published transport API on our targets.

## An echo on the same port as an HTTP application

```kotlin
val app: HttpHandler = { request ->
    if (request.path == ["echo"]) webSocket {
        incoming.collect { send(it) }
    } else api(request)
}
```

A browser may connect from the same origin. Add an explicit origin with
`webSocket(trusted = [Origin("https://ui.example")]) { … }`. Origin checks do
not authenticate a client. The default receive limit is 64 KiB per message.
[WebSocketTest](../../../engines/http-netty/test/WebSocketTest.kt) exercises both message
types and the lifetime of the block.

The adapter above would own the `@RSocketTransportApi` opt-in. The server plugin's
`RSocketSupport.kt`, next to `Routing.kt`, passes the connection to
`RSocketServer.acceptConnection` and suspends for the session's lifetime.
