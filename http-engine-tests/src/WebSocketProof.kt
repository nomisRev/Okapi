package http.engine

import arrow.core.raise.either
import http.HttpClient
import http.Path
import http.Request
import http.Response
import http.Security
import http.Status
import http.WebSocketEndpoint
import http.WebSocketMessage.Text
import http.WebSocketRefused
import http.client
import http.div
import http.oauth.ClientAuthentication
import http.oauth.OAuthClient
import http.oauth.Tokens
import http.oauth.userTokens
import http.oauth.with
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
import kotlin.test.fail
import kotlin.time.Clock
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
            assertEquals(Text("ready"), room.client(signed, id) { sessions++; receive() })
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
}
