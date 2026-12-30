package http.engine

import arrow.core.raise.either
import http.Authentication
import http.Bound
import http.HttpClient
import http.HttpHandler
import http.Path
import http.Request
import http.Response
import http.Security
import http.Status
import http.WebSocketCredential
import http.WebSocketEndpoint
import http.SocketResult.Value
import http.WebSocketMessage.Text
import http.WebSocketRefused
import http.client
import http.clientCredentials
import http.div
import http.oauth.ClientAuthentication
import http.oauth.DPoPNonces
import http.oauth.OAuthClient
import http.oauth.Tokens
import http.oauth.dpop
import http.oauth.userTokens
import http.oauth.with
import http.routes
import http.server
import http.target
import http.webSocket
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SelfSigned
import io.github.nomisrev.jwt.SigningKey
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Clock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

// RFC 9449, 4.2, 7.1 and 9. Inspect what reached the peer, including retries made by the underlying client.
internal suspend fun WebSocketContract.proveSocket() {
    val key = SigningKey.generate(Algorithm.ES256)
    val app = OAuthClient(HttpClient { fail("unexpected token exchange") },
        ClientAuthentication.Basic("app", "secret"), tokenUrl = "https://id.example.com/token", dpop = key)
    val tokens = app.userTokens(Tokens("bound", "DPoP"), Clock.System.now())
    val security = Security.bearer()
    val room = WebSocketEndpoint("rooms" / Path.string("id")).secured(security)
    val seen = mutableListOf<Request>()
    val mutex = Mutex()
    val id = "a/b 東京"
    var sessions = 0
    served({ request ->
        val attempt = mutex.withLock { seen.add(request); seen.size }
        when {
            request.path.last() == "redirect" -> Response(Status.Found, ["Location" to "/rooms/other"])
            attempt == 1 || request.path.last() == "refuse" -> Response(Status.Unauthorized, [
                "WWW-Authenticate" to "Bearer, DPoP error=\"use_dpop_nonce\"", "DPoP-Nonce" to "challenge-$attempt",
            ])
            else -> webSocket { send(Text("ready")) }.copy(headers = ["DPoP-Nonce" to "next"])
        }
    }) { client ->
        val signed = client.with(security, tokens)
        if (!supportsProofs) {
            assertFailsWith<IllegalStateException> { room.client(signed, id) { fail("opened") } }
            assertEquals(0, mutex.withLock { seen.size })
            return@served
        }
        repeat(2) {
            assertEquals(Value(Text("ready")), room.client(signed, id) { sessions++; receive() })
        }
        suspend fun refused(path: String) = assertFailsWith<WebSocketRefused> {
            room.client(signed, path) { fail("opened $path") }
        }
        val last = refused("refuse")
        assertEquals(Status.Unauthorized, last.status)
        assertEquals("challenge-5", last.headers["DPoP-Nonce"])
        assertEquals(Status.Found, refused("redirect").status)
    }
    if (!supportsProofs) return
    assertEquals(2, sessions)
    val requests = mutex.withLock { seen.toList() }
    assertEquals([id, id, id, "refuse", "refuse", "redirect"], requests.map { it.path.last() })
    val proofs = requests.map { it.headers.all("DPoP").single() }
    assertEquals(requests.size, proofs.distinct().size)
    val thumbprint = key.thumbprint()
    val nonces = requests.mapIndexed { i, request ->
        assertEquals(method, request.method)
        assertEquals(["DPoP bound"], request.headers.all("Authorization"))
        val proof = assertNotNull(either<JwtProblem, SelfSigned<JsonObject>> {
            Jwt.selfSigned(proofs[i], "dpop+jwt")
        }.getOrNull())
        assertEquals(thumbprint, proof.thumbprint)
        assertEquals(method.name, proof.claims["htm"]?.jsonPrimitive?.content)
        assertEquals(request.origin.toString() + request.target(), proof.claims["htu"]?.jsonPrimitive?.content)
        assertNotNull(proof.claims["ath"])
        proof.claims["nonce"]?.jsonPrimitive?.content
    }
    assertEquals([null, "challenge-1", "next", "next", "challenge-4", "challenge-5"], nonces)
    challengeSocket(key)
}

// RFC 9449, 9 and 11.1. A real resource can accept a nonce again but must reject the same proof.
private suspend fun WebSocketContract.challengeSocket(key: SigningKey) {
    val issuer = "https://id.example.com/token"
    val thumbprint = key.thumbprint()
    val exchanges = Channel<Pair<Request, Response>>(Channel.UNLIMITED)
    val mutex = Mutex()
    var handler: HttpHandler? = null
    served({ request ->
        // Only this loopback fixture learns its ephemeral port from the first request.
        val api = mutex.withLock {
            handler ?: run {
                val origin = checkNotNull(request.origin)
                check(origin.host == "127.0.0.1")
                val security = Security.oauth2(clientCredentials(issuer)).protectedResource(origin.toString())
                    .dpop(nonces = DPoPNonces.inMemory())
                val auth = Authentication(security, scopes = { _: String -> ["read"] }) { token ->
                    if (token != "bound") raise(Status.Unauthorized)
                    Bound("Ada", thumbprint)
                }
                routes(WebSocketEndpoint("chat").secured(security, "read").server(auth) { name -> send(Text(name)) })
                    .also { handler = it }
            }
        }
        api(request).also { exchanges.send(request to it) }
    }) { client ->
        val app = OAuthClient(HttpClient { fail("unexpected token exchange") },
            ClientAuthentication.Basic("app", "secret"), tokenUrl = issuer, dpop = key)
        val bearer = Security.bearer()
        val room = WebSocketEndpoint("chat").secured(bearer)
        val signed = client.with(bearer, app.userTokens(Tokens("bound", "DPoP"), Clock.System.now()))
        repeat(2) { assertEquals(Value(Text("Ada")), room.client(signed) { receive() }) }
        val [initial, challenge] = exchanges.receive()
        assertEquals(method, initial.method)
        assertEquals(Status.Unauthorized, challenge.status)
        assertTrue(challenge.headers["WWW-Authenticate"].orEmpty().contains("error=\"use_dpop_nonce\""))
        assertEquals("no-store", challenge.headers["Cache-Control"])
        val nonce = challenge.headers.all("DPoP-Nonce").single()
        val [retried, accepted] = exchanges.receive()
        assertNotNull(accepted.webSocket)
        assertEquals("no-store", accepted.headers["Cache-Control"])
        assertEquals([nonce], accepted.headers.all("DPoP-Nonce"))
        assertNotNull(exchanges.receive().second.webSocket)
        val replay = client.sending(bearer, {
            WebSocketCredential("bound") { [
                "Authorization" to "DPoP bound", "DPoP" to retried.headers.all("DPoP").single(),
            ] }
        }) { fail("HTTP request") }
        val refused = assertFailsWith<WebSocketRefused> { room.client(replay) { fail("reused the same proof") } }
        assertEquals(Status.Unauthorized, refused.status)
        assertTrue(refused.headers["WWW-Authenticate"].orEmpty().contains("error=\"invalid_dpop_proof\""))
        assertNull(refused.headers["DPoP-Nonce"])
        assertEquals(Status.Unauthorized, exchanges.receive().second.status)
        assertTrue(exchanges.tryReceive().isFailure)
    }
}
