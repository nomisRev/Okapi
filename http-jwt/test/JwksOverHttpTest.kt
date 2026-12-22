package http.jwt

import arrow.core.Either
import arrow.core.raise.either
import http.Content
import http.Endpoint
import http.HttpClient
import http.HttpHandler
import http.Method.GET
import http.Request
import http.Response
import http.Status
import http.json
import http.ok
import http.routes
import http.server
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwks
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SigningKey
import io.github.nomisrev.jwt.jwkSet
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class JwksOverHttpTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
    private val joe = Joe("joe", 9999999999, true)

    @Test
    fun `the document is fetched with the client of this library`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        val seen = mutableListOf<Request>()
        fun through(issuer: HttpHandler): HttpHandler = { request -> seen += request; issuer(request) }

        // An issuer made with this library.
        val issuer = routes(Endpoint(GET, ".well-known/jwks.json", ok(json<JsonObject>())).server { jwkSet(key) })
        assertEquals(Either.Right(joe), Jwt.verifier<Joe>(JwksOrThrow(HttpClient(through(issuer)), clock = clock), clock = clock).read(token))
        assertEquals(listOf(Request(GET, listOf(".well-known", "jwks.json"), headers = ["Accept" to "application/json, application/jwk-set+json"])), seen)

        // Another path, and the media type that the specification registers for the document.
        val registered: HttpHandler = { request ->
            if (request.path != listOf("oauth2", "v3", "certs")) Response(Status.NotFound)
            else Response(Status.Ok, ["Content-Type" to "application/jwk-set+json"], Content(jwkSet(key).toString()))
        }
        assertEquals(Either.Right(joe), Jwt.verifier<Joe>(JwksOrThrow(HttpClient(registered), "oauth2/v3/certs", clock = clock), clock = clock).read(token))

        // What is not the document: another status, another media type, a body that is too large to be one. No keys are handed out.
        val large = """{"keys":[],"padding":"${"x".repeat(300_000)}"}"""
        val answers = listOf(
            Response(Status.InternalServerError) to "The response has the undeclared status 500",
            Response(Status.NotFound) to "The response has the undeclared status 404",
            Response(Status.Ok, ["Content-Type" to "text/html"], Content("<html>")) to "body: is text/html, and application/json or application/jwk-set+json is expected",
            Response(Status.Ok, ["Content-Type" to "application/json"], Content(large)) to "body: is larger than 262144 bytes, the most that is read of it.",
            // The rest of this one is the text of the JSON parser.
            Response(Status.Ok, ["Content-Type" to "application/json"], Content("[]")) to "body: ",
        )
        for ((answer, said) in answers) {
            val problem = either<JwtProblem.KeysUnavailable, Jwks> { Jwks(HttpClient { answer }, clock = clock) }.leftOrNull()
            assertEquals(true, problem != null && problem.reason.startsWith(said), "$said: $problem")
        }
    }
}
