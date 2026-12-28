package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import arrow.core.raise.recover
import kotlin.test.fail
import kotlinx.coroutines.test.runTest

class WebSocketTest {
    private val request = Request(Method.GET, ["socket"])

    private val peer = object : WebSocket {
        override suspend fun send(message: WebSocketMessage) = fail("Sent outside the session")
        override val inbox = WebSocketInbox(1)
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
        assertEquals(SocketResult.Value(null), client.webSocket<String?>(request, 123) { null })
        val escaped = client.webSocket(request, 123) { this }
        assertFailsWith<StreamOver> { (escaped as SocketResult.Value).value.read() }
    }

    @Test
    fun `a server socket expires even when the block fails`() = runTest {
        lateinit var escaped: WebSocketSession
        val response = webSocket {
            escaped = this
            error("failed")
        }
        val upgrade = checkNotNull(response.webSocket)
        assertFailsWith<IllegalStateException> { upgrade.handle(peer) }
        assertFailsWith<StreamOver> { recover({ escaped.send(WebSocketMessage.Text("late")) }) { _: SocketEnd -> fail() } }
    }
}
