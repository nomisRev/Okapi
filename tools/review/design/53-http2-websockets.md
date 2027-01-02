# 53. WebSocket over HTTP/2

Advertise extended CONNECT on an HTTP/2 server. Accept a CONNECT with
`:protocol = websocket` on its path, after the usual handler and origin checks.
Preserve CONNECT for the application. The HTTP/1.1 upgrade uses 101 and a key.
The HTTP/2 handshake uses 200 on one stream and needs neither (RFC 8441, 3–5).
A regular CONNECT must never turn into a WebSocket by supplying an ordinary header.

Test a real settings exchange, refusal and success, fragments across DATA boundaries,
an orderly END_STREAM, and continued HTTP traffic on the same connection. Keep an
HTTP/1.1 client working on the same port. Use the same WebSocket codec and lifetime
on both versions wherever possible.

## Implementation

[Netty](../../../engines/http-netty/src/WebSocketHttp2.kt) reads the original HTTP/2
pseudo-headers before conversion to an HTTP/1 request. The usual conversion
uses the authority as the CONNECT target. Here the handler must see the
path and query. The server advertises `SETTINGS_ENABLE_CONNECT_PROTOCOL` on
its HTTP/2 connections, both ALPN and h2c. A successful response from an
ordinary handler would also open a tunnel (RFC 9110, 9.3.6), so only
`webSocket { … }` can accept the handshake.

The [frame tests](../../../engines/http-netty/test/Http2Test.kt) exercise interleaving and
a close with and without END_STREAM on the same frame. The Node version
uses the [runtime's extended CONNECT support](52-node-websocket.md).
