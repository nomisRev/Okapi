package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.fail
import kotlinx.coroutines.test.runTest

class WebSocketTest {
    private val request = Request(Method.GET, ["socket"])

    private val peer = object : WebSocket {
        override suspend fun send(message: WebSocketMessage) = fail("Sent outside the session")
        override suspend fun receive(): WebSocketMessage = fail("Read outside the session")
    }

    @Test
    fun `a client validates a WebSocket call before connecting`() = runTest {
        val client = HttpClient(WebSocketClient { _, _, _ -> fail("connected") }) { fail("HTTP request") }
        assertFailsWith<IllegalArgumentException> { client.webSocket(request.copy(method = Method.POST)) {} }
        assertFailsWith<IllegalArgumentException> { client.webSocket(request.copy(body = Content("data"))) {} }
        assertFailsWith<IllegalArgumentException> { client.webSocket(request, 0) {} }
        val plain = HttpClient { fail("HTTP request") }
        assertFailsWith<IllegalStateException> { plain.webSocket(request) {} }
    }

    @Test
    fun `a client keeps its engine through middleware and can return null`() = runTest {
        val sockets = WebSocketClient { sent, limit, handle ->
            assertEquals(request, sent)
            assertEquals(123, limit)
            peer.handle()
        }
        val client = HttpClient(sockets) { fail("HTTP request") }.with({ next -> next })
        assertNull(client.webSocket<String?>(request, 123) { null })
        val escaped = client.webSocket(request, 123) { this }
        assertFailsWith<StreamOver> { escaped.receive() }
    }

    @Test
    fun `a server socket expires even when the block fails`() = runTest {
        lateinit var escaped: WebSocket
        val response = webSocket {
            escaped = this
            error("failed")
        }
        val upgrade = checkNotNull(response.webSocket)
        assertFailsWith<IllegalStateException> { upgrade.handle(peer) }
        assertFailsWith<StreamOver> { escaped.send(WebSocketMessage.Text("late")) }
    }
}
