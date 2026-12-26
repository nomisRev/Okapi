package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class WebSocketEndpointTest {
    private val origin = Origin("https://chat.example")
    private val bearer = Security.bearer()
    private val chat = WebSocketEndpoint("chat").secured(bearer)
    private val peer = object : WebSocket {
        override suspend fun send(message: WebSocketMessage) = fail("unexpected send")
        override suspend fun receive(): WebSocketMessage? = null
    }

    @Test
    fun `authentication and middleware see the negotiated method before a socket opens`() = runTest {
        val auth = Authentication(bearer) { token -> if (token == "abc") "Ada" else raise(Unit) }
        val seen = mutableListOf<Method>()
        val route = chat.server(auth) { name -> assertEquals("Ada", name) }.around { operation ->
            { next -> { request -> seen += operation.method; next(request) } }
        }
        val app = routes(route)
        for (method in [Method.GET, Method.CONNECT]) {
            val request = Request(method, ["chat"])
            assertEquals("Bearer", app(request).headers["WWW-Authenticate"])
            assertEquals(Status.Unauthorized, app(request.copy(headers = ["Authorization" to "Bearer invalid"])).status)
            val accepted = app(request.copy(headers = ["Authorization" to "Bearer abc"]))
            accepted.webSocket!!.handle(peer)
            assertEquals([method, method, method], seen)
            seen.clear()
        }
        assertFailsWith<IllegalStateException> { routes(route, Endpoint(Method.CONNECT, "chat", case(Status.Ok)).server {}) }
    }

    @Test
    fun `only the declared credential is sent and no failed block is replayed`() = runTest {
        val sent = mutableListOf<String?>()
        val client = HttpClient(WebSocketClient { request, _, handle ->
            assertEquals(["chat"], request.path)
            assertEquals(origin, request.origin)
            sent += request.headers["Authorization"]
            peer.handle()
        }, origin) { fail("unexpected HTTP exchange") }
        var asked = 0
        val authorized = client.with(bearer) { asked++; "abc" }
        val maybe = WebSocketEndpoint("chat").secured(bearer.optional())
        assertFailsWith<IllegalStateException> { chat.client(client) {} }
        assertFailsWith<IllegalStateException> { chat.client(client.sending(bearer) { fail("retry") }) {} }
        assertFailsWith<IllegalArgumentException> { chat.client(authorized) { throw IllegalArgumentException() } }
        assertEquals(42, maybe.client(authorized) { 42 })
        maybe.client(client) {}
        WebSocketEndpoint("chat").client(authorized) {}
        assertEquals(2, asked)
        assertEquals(["Bearer abc", "Bearer abc", null, null], sent)
    }

    @Test
    fun `cancelling while awaiting a credential never starts a handshake`() = runTest {
        val waiting = CompletableDeferred<Unit>()
        val client = HttpClient(WebSocketClient { _, _, _ -> fail("connected") }, origin) { fail("HTTP") }
            .with(bearer) { waiting.complete(Unit); awaitCancellation() }
        val call = launch { chat.client(client) { fail("opened") } }
        waiting.await()
        call.cancelAndJoin()
    }
}
