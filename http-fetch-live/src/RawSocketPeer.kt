@file:OptIn(ExperimentalWasmJsInterop::class)

import http.Method.GET
import http.Request
import http.WebSocketMessage.Text
import http.fetch.fetchClient
import kotlin.js.Promise
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.await
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException

// The other peer uses no ws code. It answers only a masked text frame containing "a".
internal fun rawSocketPeer(): TestResult = runTest {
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

private fun rawServer(): Promise<JsAny> = js(
    """(async () => {
        const { createServer } = await import('node:http2');
        const { once } = await import('node:events');
        const server = createServer({ settings: { enableConnectProtocol: true } });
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
