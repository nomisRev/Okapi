package http

import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString

class TypedWebSocketTest {
    private class Peer(var next: WebSocketMessage? = null) : WebSocket {
        var sent: WebSocketMessage? = null
        override suspend fun receive() = next.also { next = null }
        override suspend fun send(message: WebSocketMessage) { sent = message }
    }

    @Test
    fun `a secured socket retains the contract while both handshakes run the same middleware`() = runTest {
        val bearer = Security.bearer()
        val chat = WebSocketEndpoint("chat").messages(json<Int>(), text()).secured(bearer).documented(id = "chat")
        val auth = Authentication(bearer) { token -> if (token == "abc") "Ada" else raise(Unit) }
        val methods = mutableListOf<Method>()
        val route = chat.server(auth) { name ->
            send("$name ${receive()}")
            assertNull(receive())
        }.around { operation ->
            assertIs<Secured<*, *, *, *>>(operation)
            assertEquals("chat", operation.documentation.id)
            val middleware: Middleware = { next -> { request -> methods += operation.method; next(request) } }
            middleware
        }
        assertSame(chat, route.operation)
        val app = routes(route)
        for (method in [Method.GET, Method.CONNECT]) {
            val request = Request(method, ["chat"])
            assertEquals(Status.Unauthorized, app(request).status)
            val peer = Peer(WebSocketMessage.Text("17"))
            val response = app(request.copy(headers = ["Authorization" to "Bearer abc"]))
            response.webSocket!!.handle(peer)
            assertEquals(WebSocketMessage.Text("Ada 17"), peer.sent)
        }
        assertEquals([Method.GET, Method.GET, Method.CONNECT, Method.CONNECT], methods)
    }

    @Test
    fun `the typed client reverses the codecs and checks both directions`() = runTest {
        val socket = WebSocketEndpoint("room" / Path.int("id")).messages(
            receive = json<Int>().validate("positive") { it > 0 },
            send = bytes().limit(2L),
        )
        val peer = Peer()
        val client = HttpClient(WebSocketClient { request, limit, handle ->
            assertEquals(["room", "7"], request.path)
            assertEquals(123, limit)
            peer.handle()
        }, Origin("https://chat.example")) { fail("unexpected HTTP") }
        val data = "é".encodeToByteString()
        val result = socket.client(client, 7, maxMessageBytes = 123) {
            assertFailsWith<Rejected> { send(0) }
            assertNull(peer.sent)
            send(42)
            assertEquals(WebSocketMessage.Text("42"), peer.sent)
            peer.next = WebSocketMessage.Text("é")
            assertFailsWith<Rejected> { receive() }
            peer.next = WebSocketMessage.Binary("abc".encodeToByteString())
            assertFailsWith<Rejected> { receive() }
            peer.next = WebSocketMessage.Binary(data)
            receive()
        }
        assertEquals(data, result)
    }

    @Test
    fun `a socket has no per-message content negotiation`() {
        assertFailsWith<IllegalArgumentException> { WebSocketEndpoint("chat").messages((json or json)<Int>(), text()) }
    }
}
