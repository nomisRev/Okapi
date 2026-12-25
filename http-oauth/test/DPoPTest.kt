package http.oauth

import arrow.core.Either
import arrow.core.raise.either
import http.Content
import http.Endpoint
import http.HttpClient
import http.Method.GET
import http.Origin
import http.Request
import http.Response
import http.Security
import http.Status
import http.clientCredentials
import http.invoke
import http.ok
import http.requestOrNull
import http.secured
import http.text
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SelfSigned
import io.github.nomisrev.jwt.SigningKey
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/** A client whose tokens are bound to its key (RFC 9449). */
class DPoPTest {
    private val basic = ClientAuthentication.Basic("app", "secret")

    private fun json(text: String, status: Status = Status.Ok, nonce: String? = null) =
        Response(status, if (nonce == null) ["Content-Type" to "application/json"] else ["Content-Type" to "application/json", "DPoP-Nonce" to nonce], Content(text))

    /** A server that keeps what it was sent. */
    private class Asked(val answer: suspend (Request, Int) -> Response) {
        val requests = mutableListOf<Request>()
        val http = HttpClient { request: Request ->
            requests += request
            answer(request, requests.size)
        }
        val proofs: List<String?> get() = requests.map { it.headers["DPoP"] }
    }

    private suspend fun read(proof: String?): SelfSigned<JsonObject> = either<JwtProblem, SelfSigned<JsonObject>> { Jwt.selfSigned(proof!!, "dpop+jwt") }.getOrNull()!!

    private fun JsonObject.said(name: String): String? = this[name]?.jsonPrimitive?.content

    @Test
    fun `a client with a key proves it to the token endpoint and says the nonce that the issuer asks for`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256)
        // The issuer asks for its nonce once, and then gives a token that is bound to the key.
        val issuer = Asked { request, number ->
            val nonce = read(request.headers["DPoP"]).claims.said("nonce")
            if (number == 1 || nonce == null) json("""{"error":"use_dpop_nonce"}""", Status.BadRequest, "n-1")
            else json("""{"access_token":"a","token_type":"DPoP","refresh_token":"r"}""", nonce = "n-2".takeIf { number == 2 })
        }
        val app = OAuthClient(issuer.http, basic, tokenUrl = "https://id.example.com/token?tenant=1", authorizationUrl = "https://id.example.com/authorize", dpop = key)
        assertEquals(Either.Right(Tokens("a", "DPoP", refreshToken = "r")), attempt { app.clientCredentials() })

        // Two requests, each with a proof of its own: of this key, about this request, and the second with the nonce (RFC 9449, 4.2 and 8).
        val [first, second] = issuer.proofs.map { read(it) }
        assertEquals(listOf(key.thumbprint(), key.thumbprint()), listOf(first.thumbprint, second.thumbprint))
        assertEquals(setOf("jti", "htm", "htu", "iat"), first.claims.keys)
        assertEquals(listOf("POST", "https://id.example.com/token"), listOf(first.claims.said("htm"), first.claims.said("htu")))
        assertEquals("n-1", second.claims.said("nonce"))
        assertNotEquals(first.claims.said("jti"), second.claims.said("jti"))
        // The client says who it is as before, and the form was sent again as it was.
        assertEquals(listOf("Basic YXBwOnNlY3JldA==", "Basic YXBwOnNlY3JldA=="), issuer.requests.map { it.headers["Authorization"] })
        assertEquals(issuer.requests[0].body, issuer.requests[1].body)

        // The nonce that the issuer gave last is said at once the next time: a refresh is one request.
        assertEquals(Either.Right(Tokens("a", "DPoP", refreshToken = "r")), attempt { app.refresh("r") })
        assertEquals(3, issuer.requests.size)
        assertEquals("n-2", read(issuer.proofs[2]).claims.said("nonce"))

        // A login says the key that its code is for (10).
        val login = app.started("https://app.example.com/callback")
        assertEquals(key.thumbprint(), requestOrNull(GET, "/?" + login.url.substringAfter('?'))!!.query["dpop_jkt"])
        assertFailsWith<IllegalArgumentException> { attempt { app.authorization("https://app.example.com/callback", parameters = ["dpop_jkt" to "x"]) } }

        // A client without a key sends no proof, and does not take a token that it could not use (RFC 6749, 7.1).
        val bound = Asked { _, _ -> json("""{"access_token":"a","token_type":"DPoP"}""") }
        val plain = OAuthClient(bound.http, basic, tokenUrl = "https://id.example.com/token")
        assertEquals(Either.Left(BadResponse("The token type is DPoP, and Bearer is expected.")), attempt { plain.clientCredentials() })
        assertEquals(listOf<String?>(null), bound.proofs)
        // And one with a key takes the token of an issuer that binds nothing (RFC 9449, 5).
        val unbound = Asked { _, _ -> json("""{"access_token":"a","token_type":"Bearer"}""") }
        assertEquals(Either.Right(Tokens("a", "Bearer")), attempt { OAuthClient(unbound.http, basic, tokenUrl = "https://id.example.com/token", dpop = key).clientCredentials() })
        // A secret proves nothing.
        assertFailsWith<IllegalArgumentException> { OAuthClient(unbound.http, basic, dpop = SigningKey.secret(Algorithm.HS256, ByteArray(32))) }
    }

    @Test
    fun `a token that is bound to a key goes to an API with a proof of the call`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256)
        var type = "DPoP"
        var number = 0
        val issuer = Asked { _, _ -> json("""{"access_token":"token-${++number}","token_type":"$type"}""") }
        val app = OAuthClient(issuer.http, basic, tokenUrl = "https://id.example.com/token", dpop = key)
        val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
        val users = Endpoint(GET, "users", ok(text())).secured(oauth)
        var answer: suspend (Request, Int) -> Response = { _, _ -> Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello")) }
        val api = Asked { request, count -> answer(request, count) }
        suspend fun call(client: HttpClient): String? = either<Unit, String> { context(client) { users() } }.getOrNull()

        val calling = api.http.with(oauth, app.clientCredentialsTokens(), Origin("https://api.example.com"))
        assertEquals("hello", call(calling))
        // The token is said as one that is bound, and the proof is about this call and this token (RFC 9449, 7.1 and 4.2).
        assertEquals("DPoP token-1", api.requests[0].headers["Authorization"])
        val proof = read(api.proofs[0])
        assertEquals(key.thumbprint(), proof.thumbprint)
        assertEquals(listOf("GET", "https://api.example.com/users", challenge("token-1")), listOf("htm", "htu", "ath").map { proof.claims.said(it) })

        // An API that asks for a nonce is asked once more, with it (9), and the token is not renewed for that.
        answer = { request, _ ->
            if (read(request.headers["DPoP"]).claims.said("nonce") == "api-1") Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello"))
            else Response(Status.Unauthorized, ["WWW-Authenticate" to """DPoP error="use_dpop_nonce"""", "DPoP-Nonce" to "api-1"])
        }
        assertEquals("hello", call(calling))
        assertEquals(3, api.requests.size)
        assertEquals(1, issuer.requests.size)
        assertEquals("DPoP token-1", api.requests[2].headers["Authorization"])
        // A token that the API refuses is renewed as before, and the new one is proved as well.
        answer = { request, _ -> if (request.headers["Authorization"] == "DPoP token-2") Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello")) else Response(Status.Unauthorized, ["WWW-Authenticate" to """DPoP error="invalid_token""""]) }
        assertEquals("hello", call(calling))
        assertEquals(challenge("token-2"), read(api.proofs.last()).claims.said("ath"))
        answer = { _, _ -> Response(Status.Ok, ["Content-Type" to "text/plain"], Content("hello")) }

        // Where the API is, is said by the name of the API when the security has one (RFC 9728), and it has to be said somewhere.
        val named = oauth.protectedResource("https://files.example.com/v1")
        val files = Endpoint(GET, "files", ok(text())).secured(named)
        either<Unit, String> { context(api.http.with(named, app.clientCredentialsTokens())) { files() } }.getOrNull()!!
        assertEquals("https://files.example.com/files", read(api.proofs.last()).claims.said("htu"))
        assertFailsWith<IllegalStateException> { call(api.http.with(oauth, app.clientCredentialsTokens())) }

        // A call that is written by hand, such as the one to the UserInfo endpoint, is proved when it says the token as one that is bound.
        val byHand = app.proving(api.http).at("https://id.example.com/userinfo").http
        byHand(Request(GET, [], headers = ["Authorization" to "DPoP token-1"]))
        assertEquals(listOf("https://id.example.com/userinfo", challenge("token-1")), listOf("htu", "ath").map { read(api.proofs.last()).claims.said(it) })
        byHand(Request(GET, [], headers = ["Authorization" to "Bearer token-1"]))
        assertEquals(null, api.proofs.last())

        // A token that the issuer did not bind goes as it always did, without a proof.
        type = "Bearer"
        assertEquals("hello", call(api.http.with(oauth, app.clientCredentialsTokens())))
        assertEquals(listOf("Bearer token-5", null), listOf(api.requests.last().headers["Authorization"], api.proofs.last()))
    }
}
