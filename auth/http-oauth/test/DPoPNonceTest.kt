package http.oauth

import arrow.core.raise.either
import http.Content
import http.Headers
import http.Method.CONNECT
import http.Method.GET
import http.Method.POST
import http.Origin
import http.Request
import http.Response
import http.Status
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SelfSigned
import io.github.nomisrev.jwt.SigningKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

class DPoPNonceTest {
    private val api = Origin("https://api.example.com")
    private val request = Request(CONNECT, ["chat"], origin = api)
    private val challenge: Headers = ["WWW-Authenticate" to "DPoP error=\"use_dpop_nonce\""]

    private suspend fun nonce(headers: Headers): String? {
        val token = headers.all("DPoP").single()
        val proof = either<JwtProblem, SelfSigned<JsonObject>> { Jwt.selfSigned(token, "dpop+jwt") }.getOrNull()!!
        return proof.claims["nonce"]?.jsonPrimitive?.content
    }

    @Test
    fun `only the DPoP challenge can ask for a retry`() {
        val fields: Headers = [
            "WWW-Authenticate" to """Basic realm="a, b", Negotiate YWJjZA==, dPoP realm="quote\", x"""",
            "WWW-Authenticate" to """ERROR = "use_dpop_\nonce", Bearer error=invalid_token""",
        ]
        assertTrue(fields.asksDPoPNonce())
        assertTrue(Headers.of("WWW-Authenticate" to "DPoP error=use_dpop_nonce").asksDPoPNonce())
        assertTrue(Headers.of("WWW-Authenticate" to "Bearer , Basic\t, DPoP error=\"use_dpop_nonce\", Other\t").asksDPoPNonce())
        for (field in [
            "DPoP\terror=use_dpop_nonce",
            "Bearer error=use_dpop_nonce",
            "DPoP realm=api, Bearer error=use_dpop_nonce",
            "DPoP error=use_dpop_nonce_extra",
            "DPoP error=USE_DPOP_NONCE",
            "DPoP error=use_dpop_nonce, Error=invalid_token",
            "DPoP error_description=use_dpop_nonce",
            """Basic realm="a, DPoP error=use_dpop_nonce, b"""",
            """DPoP error="use_dpop_nonce""",
            """DPoP error="use_dpop_nonce"extra""",
        ]) assertFalse(Headers.of("WWW-Authenticate" to field).asksDPoPNonce(), field)
    }

    @Test
    fun `a challenge pins the nonce for this attempt while success updates later calls`() = runTest {
        val proofs = Proofs(SigningKey.generate(Algorithm.ES256), Clock.System)
        val socket = proofs.socket(api, "bound")
        val another = proofs.socket(api, "bound")
        assertNull(nonce(socket.prepare(request)))
        assertNull(nonce(another.prepare(request)))
        assertTrue(socket.challenge(Status.Unauthorized, challenge + ("DPoP-Nonce" to "mine")))
        assertTrue(another.challenge(Status.Unauthorized, challenge + ("DPoP-Nonce" to "other")))
        assertEquals("other", nonce(another.prepare(request)))
        another.accepted(["DPoP-Nonce" to "theirs"])
        assertEquals("mine", nonce(socket.prepare(request)))
        assertEquals("theirs", nonce(proofs.socket(api, "bound").prepare(request)))
        socket.accepted(["DPoP-Nonce" to "next,opaque"])
        proofs.send({
            assertEquals("next,opaque", nonce(it.headers))
            Response(Status.Ok)
        }, Request(GET, ["users"]), api, "bound")
        val other = Origin("https://other.example.com")
        assertNull(nonce(proofs.socket(other, "bound").prepare(request.copy(origin = other))))
    }

    @Test
    fun `an invalid nonce or unrelated refusal cannot affect later handshakes`() = runTest {
        val proofs = Proofs(SigningKey.generate(Algorithm.ES256), Clock.System)
        val socket = proofs.socket(api, "bound")
        val good = challenge + ("DPoP-Nonce" to "ignored")
        assertFalse(socket.challenge(Status.BadRequest, good))
        assertFalse(socket.challenge(Status.Unauthorized, ["WWW-Authenticate" to "Bearer error=use_dpop_nonce", "DPoP-Nonce" to "ignored"]))
        val invalid: List<Headers> = [
            challenge, good + ("dpop-nonce" to "again"), challenge + ("DPoP-Nonce" to ""),
            challenge + ("DPoP-Nonce" to "a b"), challenge + ("DPoP-Nonce" to "a\"b"),
            challenge + ("DPoP-Nonce" to "a\\b"), challenge + ("DPoP-Nonce" to "â"),
        ]
        for (fields in invalid) {
            assertFalse(socket.challenge(Status.Unauthorized, fields))
            socket.accepted(fields)
        }
        assertNull(nonce(proofs.socket(api, "bound").prepare(request)))
    }

    @Test
    fun `a resource 400 and an issuer 401 cannot trigger a nonce retry`() = runTest {
        val proofs = Proofs(SigningKey.generate(Algorithm.ES256), Clock.System)
        val post = Request(POST, ["orders"], body = Content("order"))
        var resources = 0
        proofs.send({
            resources++
            Response(Status.BadRequest, ["DPoP-Nonce" to "api"], Content("""{"error":"use_dpop_nonce"}"""))
        }, post, api, "bound")
        var issuers = 0
        proofs.send({
            issuers++
            Response(Status.Unauthorized, challenge + ("DPoP-Nonce" to "issuer"))
        }, Request(POST, ["token"]), api, null)
        assertEquals([1, 1], [resources, issuers])
    }

    @Test
    fun `an HTTP resource does not request another proof by mentioning the error in a description`() = runTest {
        val proofs = Proofs(SigningKey.generate(Algorithm.ES256), Clock.System)
        var calls = 0
        proofs.send({
            calls++
            Response(Status.Unauthorized, [
                "WWW-Authenticate" to """DPoP error=invalid_token, error_description="use_dpop_nonce"""",
                "DPoP-Nonce" to "ignored",
            ])
        }, Request(GET, ["users"]), api, "bound")
        assertEquals(1, calls)
    }
}
