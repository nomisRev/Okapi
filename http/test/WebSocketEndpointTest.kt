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
        override val inbox = WebSocketInbox(1)
    }

    @Test
    fun `authentication and middleware see the negotiated method before a socket opens`() = runTest {
        val auth = Authentication(bearer) { token -> if (token == "abc") "Ada" else raise(Status.Unauthorized) }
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
        assertFailsWith<IllegalStateException> { routes(route, Endpoint(Method.CONNECT, "chat", case(Status.Ok)).server { Status.Ok }) }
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
        assertEquals(SocketResult.Value(42), maybe.client(authorized) { 42 })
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

    private fun proofClient(
        proof: WebSocketHandshake,
        security: Security<String, Security.Kind> = bearer,
        connectWithProof: suspend (suspend (Method) -> Headers, suspend WebSocket.(Headers) -> Unit) -> Unit,
    ): HttpClient {
        val engine = object : WebSocketClient {
            override suspend fun connect(request: Request, maxMessageBytes: Int, handle: suspend WebSocket.() -> Unit) =
                fail("A bound credential escaped to the plain handshake")

            override suspend fun connect(
                request: Request,
                maxMessageBytes: Int,
                prepare: suspend (Method) -> Headers,
                handle: suspend WebSocket.(Headers) -> Unit,
            ) {
                assertEquals(Request(Method.GET, ["chat"], origin = origin), request)
                connectWithProof(prepare, handle)
            }
        }
        return HttpClient(engine, origin) { fail("HTTP") }
            .sending(security, { WebSocketCredential("abc", proof) }) { fail("retry") }
    }

    @Test
    fun `a proof-bound credential cannot appear in the engine target`() = runTest {
        val key = Security.apiKey(Query.string("key"))
        val client = proofClient({ fail("signed") }, key) { _, _ -> fail("connected") }
        val secured = WebSocketEndpoint("chat").secured(key)
        assertFailsWith<IllegalStateException> { secured.client(client) { fail("opened") } }
    }

    @Test
    fun `only the negotiated method can change and neither proof nor session is replayed`() = runTest {
        val maybe = WebSocketEndpoint("chat").secured(bearer.optional())
        var signed = 0
        var opened = 0
        for (method in [Method.GET, Method.CONNECT]) {
            val client = proofClient({ request ->
                signed++
                assertEquals(method, request.method)
                assertEquals(origin, request.origin)
                assertEquals(["chat"], request.path)
                assertEquals("Bearer abc", request.headers["Authorization"])
                request.headers + ("Proof" to "signed")
            }) { prepare, handle ->
                assertFailsWith<IllegalStateException> { peer.handle([]) }
                assertFailsWith<IllegalArgumentException> { prepare(Method.POST) }
                assertEquals("signed", prepare(method)["Proof"])
                assertFailsWith<IllegalStateException> { prepare(method) }
                peer.handle([])
                assertFailsWith<IllegalStateException> { peer.handle([]) }
            }
            maybe.client(client) { opened++ }
        }
        assertEquals(2, signed)
        assertEquals(2, opened)
    }

    @Test
    fun `a challenge gets one new attempt and the previous callbacks expire`() = runTest {
        val methods = mutableListOf<Method>()
        val proof = object : WebSocketHandshake {
            override suspend fun prepare(request: Request): Headers {
                methods += request.method
                return request.headers
            }
            override suspend fun challenge(status: Status, headers: Headers): Boolean =
                status == Status.Unauthorized && headers["Challenge"] == "again"
            override suspend fun accepted(headers: Headers) {
                assertEquals("ready", headers["Result"])
            }
        }
        lateinit var stale: suspend WebSocket.(Headers) -> Unit
        var attempts = 0
        val client = proofClient(proof) { prepare, open ->
            if (++attempts == 1) {
                prepare(Method.GET)
                stale = open
                throw WebSocketRefused(Status.Unauthorized, ["Challenge" to "again"])
            }
            prepare(Method.CONNECT)
            assertFailsWith<IllegalStateException> { peer.stale([]) }
            peer.open(["Result" to "ready"])
        }
        assertEquals(SocketResult.Value(42), chat.client(client) { 42 })
        assertEquals([Method.GET, Method.CONNECT], methods)
    }

    @Test
    fun `only a refusal before opening can cause a second handshake`() = runTest {
        var challenges = 0
        val proof = object : WebSocketHandshake {
            override suspend fun prepare(request: Request): Headers = request.headers
            override suspend fun challenge(status: Status, headers: Headers): Boolean {
                challenges++
                return true
            }
        }
        var attempts = 0
        val refused = proofClient(proof) { prepare, _ ->
            prepare(Method.CONNECT)
            throw WebSocketRefused(Status.Unauthorized, ["Attempt" to (++attempts).toString()])
        }
        val last = assertFailsWith<WebSocketRefused> { chat.client(refused) { fail("opened") } }
        assertEquals("2", last.headers["Attempt"])
        assertEquals(2, challenges)

        val accepted = proofClient(proof) { prepare, open ->
            prepare(Method.CONNECT)
            peer.open([])
        }
        var sessions = 0
        assertFailsWith<WebSocketRefused> {
            chat.client(accepted) {
                sessions++
                throw WebSocketRefused(Status.Unauthorized, [])
            }
        }
        assertEquals(1, sessions)
        assertEquals(2, challenges)
    }

    @Test
    fun `cancelling while handling a challenge cannot start another attempt`() = runTest {
        val waiting = CompletableDeferred<Unit>()
        val proof = object : WebSocketHandshake {
            override suspend fun prepare(request: Request): Headers = request.headers
            override suspend fun challenge(status: Status, headers: Headers): Boolean {
                waiting.complete(Unit)
                awaitCancellation()
            }
        }
        var attempts = 0
        val client = proofClient(proof) { prepare, _ ->
            attempts++
            prepare(Method.CONNECT)
            throw WebSocketRefused(Status.Unauthorized, [])
        }
        val call = launch { chat.client(client) { fail("opened") } }
        waiting.await()
        call.cancelAndJoin()
        assertEquals(1, attempts)
    }

    @Test
    fun `an engine cannot prepare or open after cancellation during signing`() = runTest {
        val waiting = CompletableDeferred<Unit>()
        lateinit var prepare: suspend (Method) -> Headers
        lateinit var handle: suspend WebSocket.(Headers) -> Unit
        val client = proofClient({ waiting.complete(Unit); awaitCancellation() }) { sign, open ->
            prepare = sign
            handle = open
            sign(Method.CONNECT)
            fail("returned a proof")
        }
        val call = launch { chat.client(client) { fail("opened") } }
        waiting.await()
        call.cancelAndJoin()
        assertFailsWith<IllegalStateException> { prepare(Method.GET) }
        assertFailsWith<IllegalStateException> { peer.handle([]) }
    }

    @Test
    fun `an engine without preparation cannot send a bound token and raw strings cannot bypass DPoP`() = runTest {
        val client = HttpClient(WebSocketClient { _, _, _ -> fail("connected") }, origin) { fail("HTTP") }
        val bound = client.sending(bearer, { WebSocketCredential("abc") { fail("signed before negotiation") } }) { fail("retry") }
        assertFailsWith<IllegalStateException> { chat.client(bound) {} }
        val api = Security.oauth2(clientCredentials("https://id.example/token")).protectedResource(origin.toString())
        for (mixed in [false, true]) {
            val scheme = DPoP(api, mixed, ["ES256"]) { DPoP.Proof.Invalid }
            val secured = WebSocketEndpoint("chat").secured(scheme)
            val raw = client.with(scheme) { fail("cannot distinguish token types") }
            assertFailsWith<IllegalStateException> { secured.client(raw) {} }
        }
    }
}
