package http.netty

import arrow.fx.coroutines.resourceScope
import http.ConnectionFailed
import http.Content
import http.HttpClient
import http.Method.CONNECT
import http.Method.GET
import http.Request
import http.Response
import http.Security
import http.Status
import http.WebSocketCredential
import http.WebSocketEndpoint
import http.WebSocketHandshake
import http.SocketResult.Value
import http.WebSocketMessage.Text
import http.client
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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.encodeToByteString

class WebSocketClientTest {
    private val bearer = Security.bearer()
    private val chat = WebSocketEndpoint("chat").secured(bearer)

    private fun HttpClient.signing(proof: WebSocketHandshake) =
        sending(bearer, { WebSocketCredential("token", proof) }) { fail("unexpected HTTP call") }

    @Test
    fun `a failed or cancelled proof releases the channel without sending a handshake`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                for (h2c in [false, true]) {
                    val attempted = CompletableDeferred<Unit>()
                    val server = nettyServer({ request ->
                        if (request.path == ["chat"]) attempted.complete(Unit)
                        Response(Status.Ok)
                    }, host = "127.0.0.1", h2c = h2c)
                    // The client pipeline belongs to the connection on HTTP/1 and to the child stream on HTTP/2.
                    val closed = Channel<Unit>(Channel.UNLIMITED)
                    val http = nettyClient("http://127.0.0.1:${server.port}", h2c = h2c, pipeline = {
                        channel().closeFuture().addListener { closed.trySend(Unit) }
                    })
                    val failure = assertFailsWith<IllegalArgumentException> {
                        chat.client(http.signing { throw IllegalArgumentException("signing failed") }) { fail("opened") }
                    }
                    assertEquals("signing failed", failure.message)
                    closed.receive()

                    val signing = CompletableDeferred<Unit>()
                    val waiting = http.signing { request ->
                        assertEquals(if (h2c) CONNECT else GET, request.method)
                        signing.complete(Unit)
                        awaitCancellation()
                    }
                    val opening = launch { chat.client(waiting) { fail("opened") } }
                    signing.await()
                    opening.cancelAndJoin()
                    closed.receive()
                    assertEquals(Status.Ok, http(Request(GET, ["hello"])).status)
                    assertTrue(!attempted.isCompleted)
                }
            }
        }
    }

    @Test
    fun `both peers can close immediately after one message`() = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                for (h2c in [false, true]) {
                    val server = nettyServer({ webSocket { send(Text("bye")) } }, host = "127.0.0.1", h2c = h2c)
                    val http = nettyClient("http://127.0.0.1:${server.port}", h2c = h2c)
                    repeat(30) {
                        assertEquals(Value(Text("bye")), http.webSocket(Request(GET, ["bye"])) { receive() })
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
                // RFC 8441, 3. A client must know CONNECT is available before asking for a proof.
                assertFailsWith<ConnectionFailed> {
                    chat.client(http.signing { fail("signed before SETTINGS") }) { fail("opened") }
                }
                assertEquals(Status.Forbidden, http(Request(GET, ["hello"])).status)
                assertTrue(!attempted.isCompleted)
            }
        }
    }
}
