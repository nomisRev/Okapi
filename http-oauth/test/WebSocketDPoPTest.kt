package http.oauth

import arrow.core.raise.either
import http.Authentication
import http.Bound
import http.Header
import http.Headers
import http.HttpClient
import http.Method
import http.Method.CONNECT
import http.Method.GET
import http.Origin
import http.Path
import http.Query
import http.Request
import http.Response
import http.Security
import http.Status
import http.WebSocket
import http.WebSocketClient
import http.WebSocketEndpoint
import http.WebSocketMessage
import http.client
import http.clientCredentials
import http.div
import http.routes
import http.server
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SelfSigned
import io.github.nomisrev.jwt.SigningKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Clock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

class WebSocketDPoPTest {
    private val origin = Origin("https://api.example.com:8443")
    private val oauth = Security.oauth2(clientCredentials("https://id.example.com/token")).protectedResource(origin.toString())
    private val basic = ClientAuthentication.Basic("app", "secret")
    private val unused = HttpClient { fail("unexpected HTTP call") }
    private val peer = object : WebSocket {
        override suspend fun send(message: WebSocketMessage) = fail("unexpected send")
        override val inbox = http.WebSocketInbox(1)
    }

    @Test
    fun `a bound token proves the negotiated WebSocket method to the typed server`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256)
        val app = OAuthClient(unused, basic, tokenUrl = "https://id.example.com/token", dpop = key)
        val tokens = app.userTokens(Tokens("bound", "DPoP"), Clock.System.now())
        // RFC 9449, 9. A nonce from an earlier API response belongs to the socket at the same origin.
        app.proofs!!.send({ Response(Status.Ok, ["DPoP-Nonce" to "cached"]) }, Request(GET, ["users"]), origin, "bound")
        val ids: MutableSet<String> = mutableSetOf()
        for (security in [oauth.dpop(), oauth.dpop(orBearer = true)]) {
            val chat = WebSocketEndpoint("rooms" / Path.int("id")).secured(security, "read")
            val auth = Authentication(security, scopes = { _: String -> ["read"] }) { token ->
                if (token != "bound") raise(Status.Unauthorized)
                Bound("Ada", key.thumbprint())
            }
            val server = routes(chat.server(auth) { name, room ->
                assertEquals("Ada", name)
                assertEquals(42, room)
            })
            for (method in [GET, CONNECT]) {
                val engine = object : WebSocketClient {
                    override suspend fun connect(request: Request, maxMessageBytes: Int, handle: suspend WebSocket.() -> Unit) =
                        fail("bound credential sent without a proof")

                    override suspend fun connect(
                        request: Request,
                        maxMessageBytes: Int,
                        prepare: suspend (Method) -> Headers,
                        handle: suspend WebSocket.(Headers) -> Unit,
                    ) {
                        assertEquals(null, request.headers["Authorization"])
                        val sent = request.copy(method = method, headers = prepare(method))
                        assertEquals("DPoP bound", sent.headers.all("Authorization").single())
                        val jwt = sent.headers.all("DPoP").single()
                        val proof = either<JwtProblem, SelfSigned<JsonObject>> { Jwt.selfSigned(jwt, "dpop+jwt") }.getOrNull()!!
                        val claims = proof.claims
                        assertEquals(method.name, claims["htm"]?.jsonPrimitive?.content)
                        assertEquals("https://api.example.com:8443/rooms/42", claims["htu"]?.jsonPrimitive?.content)
                        assertEquals("cached", claims["nonce"]?.jsonPrimitive?.content)
                        assertTrue(ids.add(claims.getValue("jti").jsonPrimitive.content))
                        // Wrong method and replay both fail before the handler runs (RFC 9449, 4.3 and 11.1).
                        assertEquals(Status.Unauthorized, server(sent.copy(method = if (method == GET) CONNECT else GET)).status)
                        assertNotNull(server(sent).webSocket).handle(peer)
                        assertEquals(Status.Unauthorized, server(sent).status)
                        peer.handle(Headers.Empty)
                    }
                }
                val client = HttpClient(engine, origin) { fail("HTTP request") }.with(security, tokens)
                assertEquals(http.SocketResult.Value("opened"), chat.client(client, 42) { "opened" })
            }
        }
    }

    @Test
    fun `a bound socket token cannot be written into a URL or a custom header`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256)
        val app = OAuthClient(unused, basic, tokenUrl = "https://id.example.com/token", dpop = key)
        val tokens = app.userTokens(Tokens("bound", "dpop"), Clock.System.now())
        assertFailsWith<IllegalStateException> { tokens.handshake(Security.apiKey(Query.string("token")), origin) }
        assertFailsWith<IllegalStateException> { tokens.handshake(Security.apiKey(Header.string("X-Token")), origin) }
        assertFailsWith<IllegalStateException> { tokens.handshake(oauth.transform({ it }, { it }), origin) }
        assertNotNull(tokens.handshake(oauth, origin).proof)
    }

    @Test
    fun `a named socket rejects a different destination before acquiring a token`() = runTest {
        val tokens = OAuthClient(unused, basic).clientCredentialsTokens()
        val client = HttpClient(WebSocketClient { _, _, _ -> fail("connected") }, Origin("https://elsewhere.example")) {
            fail("HTTP request")
        }
        val room = WebSocketEndpoint("room")
        val strict = oauth.dpop()
        val wrapped = oauth.transform({ it }, { it })
        assertFailsWith<IllegalStateException> { room.secured(strict).client(client.with(strict, tokens)) { fail("opened") } }
        assertFailsWith<IllegalStateException> { room.secured(wrapped).client(client.with(wrapped, tokens)) { fail("opened") } }
    }

    @Test
    fun `only an unbound token for a socket that permits bearer may bypass proof preparation`() = runTest {
        val keyless = OAuthClient(unused, basic)
        val unbound = keyless.userTokens(Tokens("plain", "bearer"), Clock.System.now())
        val bound = keyless.userTokens(Tokens("bound", "DPoP"), Clock.System.now())
        val unknown = keyless.userTokens(Tokens("secret", "unknown"), Clock.System.now())
        val strict = oauth.dpop()
        val both = oauth.dpop(orBearer = true)
        val sent = mutableListOf<Headers>()
        val client = HttpClient(WebSocketClient { request, _, handle ->
            sent += request.headers
            peer.handle()
        }, origin) { fail("HTTP request") }
        val room = WebSocketEndpoint("room")
        assertFailsWith<IllegalStateException> { room.secured(strict).client(client.with(strict, unbound)) { fail("opened") } }
        assertFailsWith<IllegalStateException> { room.secured(both).client(client.with(both, bound)) { fail("opened") } }
        assertFailsWith<IllegalStateException> { room.secured(both).client(client.with(both, unknown)) { fail("opened") } }
        room.secured(both).client(client.with(both, unbound)) {}
        assertEquals("Bearer plain", sent.single()["Authorization"])
        assertEquals(null, sent.single()["DPoP"])
    }
}
