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
    val server = rawServer(true).await()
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
