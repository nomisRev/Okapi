package http.netty

import arrow.fx.coroutines.resourceScope
import http.ConnectionFailed
import http.Content
import http.Method.CONNECT
import http.Method.GET
import http.Request
import http.Response
import http.Status
import http.WebSocketMessage.Text
import http.connection
import http.decodeToString
import http.engine.TestCertificates
import http.webSocket
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.encodeToByteString

class WebSocketClientTest {
    @Test
    fun `both peers can close immediately after one message`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                for (h2c in [false, true]) {
                    val server = nettyServer({ webSocket { send(Text("bye")) } }, host = "127.0.0.1", h2c = h2c)
                    val http = nettyClient("http://127.0.0.1:${server.port}", h2c = h2c)
                    repeat(30) {
                        assertEquals(Text("bye"), http.webSocket(Request(GET, ["bye"])) { receive() })
                    }
                }
            }
        }
    }

    @Test
    fun `a refusal does not wait for the end of its body`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                val server = nettyServer({
                    Response(Status.Forbidden, body = Content(flow {
                        emit("no".encodeToByteString())
                        awaitCancellation()
                    }))
                }, host = "127.0.0.1")
                val http = nettyClient("http://127.0.0.1:${server.port}")
                assertFailsWith<ConnectionFailed> {
                    http.webSocket(Request(GET, ["chat"])) { fail("unexpected connection") }
                }
                Unit
            }
        }
    }

    @Test
    fun `a server may not select an unoffered extension or protocol`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                for (h2c in [false, true]) {
                    val server = nettyServer({ request ->
                        val field = request.path.single()
                        webSocket { receive() }.copy(headers = [field to "unoffered"])
                    }, host = "127.0.0.1", h2c = h2c)
                    val http = nettyClient("http://127.0.0.1:${server.port}", h2c = h2c)
                    for (field in ["Sec-WebSocket-Extensions", "Sec-WebSocket-Protocol"]) {
                        assertFailsWith<ConnectionFailed> {
                            http.webSocket(Request(GET, [field])) { fail("unexpected $field") }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `a WebSocket shares the TLS connection with concurrent and subsequent requests`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                val seen = CompletableDeferred<Request>()
                val server = nettyServer({ request ->
                    val port = connection()!!.port.toString()
                    if (request.method == CONNECT) {
                        seen.complete(request)
                        webSocket {
                            send(Text(port))
                            receive()
                        }
                    } else Response(Status.Ok, body = Content(port))
                }, host = "127.0.0.1", tls = TestCertificates.localhost)
                val http = nettyClient("https://127.0.0.1:${server.port}", trust = [TestCertificates.authority])
                suspend fun getPort() = http(Request(GET, ["port"])).body.decodeToString()
                val port = getPort()
                http.webSocket(Request(GET, ["chat"], headers = ["Authorization" to "Bearer example"])) {
                    assertEquals(Text(port), receive())
                    val headers = seen.await().headers
                    assertEquals("Bearer example", headers["Authorization"])
                    assertNull(headers["Sec-WebSocket-Key"])
                    assertNull(headers["Upgrade"])
                    assertEquals(port, getPort())
                }
                assertEquals(port, getPort())
            }
        }
    }

    @Test
    fun `a client sends no extended CONNECT without the setting`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                val attempted = CompletableDeferred<Unit>()
                val server = nettyServer({ request ->
                    if (request.method == CONNECT) attempted.complete(Unit)
                    Response(Status.Forbidden)
                }, host = "127.0.0.1", h2c = true, http2 = { initialSettings().connectProtocolEnabled(false) })
                val http = nettyClient("http://127.0.0.1:${server.port}", h2c = true)
                val failure = assertFailsWith<ConnectionFailed> {
                    http.webSocket(Request(GET, ["chat"])) { fail("unexpected connection") }
                }
                assertTrue("did not enable extended CONNECT" in failure.message.orEmpty())
                assertEquals(Status.Forbidden, http(Request(GET, ["hello"])).status)
                assertTrue(!attempted.isCompleted)
            }
        }
    }
}
