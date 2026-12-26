@file:OptIn(ExperimentalWasmJsInterop::class)

import http.ConnectionFailed
import http.Method.GET
import http.Request
import http.Security
import http.WebSocketCredential
import http.WebSocketEndpoint
import http.WebSocketMessage.Text
import http.WebSocketRefused
import http.client
import http.fetch.fetchClient
import kotlin.js.Promise
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail
import kotlinx.coroutines.await
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException

// The other peer uses no ws code. It answers only a masked text frame containing "a".
internal fun rawSocketPeer(): TestResult = runTest {
    for (http2 in [false, true]) {
        val peer = refusingPeer(http2).await()
        try {
            val security = Security.bearer()
            val client = fetchClient("http://127.0.0.1:${portOf(peer)}", nodeHttp2WebSockets = http2)
                .sending(security, { WebSocketCredential("token") { it.headers } }) { fail("HTTP request") }
            suspend fun connect(path: String) {
                WebSocketEndpoint(path).secured(security).client(client) { fail("opened after refusal") }
            }
            val refusal = assertFailsWith<WebSocketRefused> { connect("duplicates") }
            assertEquals(["one", "two"], refusal.headers.all("DPoP-Nonce"))
            if (!http2) assertFailsWith<ConnectionFailed> { connect("invalid") }
        } finally {
            closePeer(peer)
        }
    }
    val disabled = rawServer(false).await()
    try {
        val bearer = Security.bearer()
        val client = fetchClient("http://127.0.0.1:${portOf(disabled)}", nodeHttp2WebSockets = true)
            .sending(bearer, { WebSocketCredential("token") { fail("signed before SETTINGS") } }) { fail("HTTP request") }
        assertFailsWith<ConnectionFailed> {
            WebSocketEndpoint("room").secured(bearer).client(client) { fail("opened without SETTINGS") }
        }
    } finally {
        closePeer(disabled)
    }
    val server = rawServer().await()
    try {
        val client = fetchClient("http://127.0.0.1:${portOf(server)}", nodeHttp2WebSockets = true)
        for (name in ["sec-websocket-extensions", "sec-websocket-protocol"]) {
            assertFailsWith<IOException> {
                client.webSocket(Request(GET, [name])) { error("Opened after an unsolicited $name") }
            }
        }
        client.webSocket(Request(GET, ["mask"])) {
            send(Text("a"))
            assertEquals(Text("ok"), receive())
        }
    } finally {
        closePeer(server)
    }
}

private fun portOf(server: JsAny): Int = js("server.address().port")
private fun closePeer(server: JsAny): Unit = js("void server.close()")

// Leave the response body open. The client must release the refused exchange on the head alone.
private fun refusingPeer(http2: Boolean): Promise<JsAny> = js(
    """(async () => {
        const { once } = await import('node:events');
        const server = http2
            ? (await import('node:http2')).createServer({ settings: { enableConnectProtocol: true } })
            : (await import('node:http')).createServer();
        if (http2) server.on('stream', stream => {
            stream.on('error', () => stream.destroy());
            stream.respond({ ':status': 401, 'dpop-nonce': ['one', 'two'] });
        });
        else server.on('upgrade', (req, socket) => {
            socket.on('error', () => socket.destroy());
            socket.on('end', () => socket.destroy());
            const code = req.url === '/invalid' ? 600 : 401;
            socket.write('HTTP/1.1 ' + code + ' Refused\r\nDPoP-Nonce: one\r\nDPoP-Nonce: two\r\n\r\n');
        });
        server.listen(0, '127.0.0.1');
        await once(server, 'listening');
        return server;
    })()""",
)

private fun rawServer(enabled: Boolean = true): Promise<JsAny> = js(
    """(async () => {
        const { createServer } = await import('node:http2');
        const { once } = await import('node:events');
        const server = createServer({ settings: { enableConnectProtocol: enabled } });
        server.on('stream', (stream, headers) => {
            stream.on('error', () => stream.destroy());
            if (headers[':method'] !== 'CONNECT' || headers[':protocol'] !== 'websocket')
                return stream.close();
            const name = headers[':path'].slice(1);
            if (name !== 'mask') {
                stream.respond({ ':status': 200, [name]: 'not-offered' });
                return stream.end();
            }
            stream.respond({ ':status': 200 });
            const bytes = [];
            stream.on('data', chunk => {
                bytes.push(...chunk);
                if (bytes.length >= 2 && (bytes[0] !== 129 || bytes[1] !== 129)) return stream.close();
                if (bytes.length < 7) return;
                if ((bytes[2] ^ bytes[6]) !== 97) return stream.close();
                stream.removeAllListeners('data');
                stream.end(Buffer.from([129, 2, 111, 107, 136, 2, 3, 232]));
            });
        });
        server.listen(0, '127.0.0.1');
        await once(server, 'listening');
        return server;
    })()""",
)
