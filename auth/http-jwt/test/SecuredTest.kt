package http.jwt

import arrow.core.Either
import arrow.core.raise.either
import arrow.core.raise.ensure
import arrow.core.raise.withError
import http.Authentication
import http.Endpoint
import http.GeneratedApi
import http.HttpClient
import http.HttpHandler
import http.Method.GET
import http.Output
import http.Request
import http.Response
import http.Security
import http.Status
import http.case
import http.client
import http.clientCredentials
import http.json
import http.ok
import http.oneOf
import http.only
import http.routes
import http.secured
import http.server
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SigningKey
import io.github.nomisrev.jwt.jwkSet
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** An API that lets in the access tokens of its issuer: the server of the API, a client of it, and the issuer are all made with this library. */
class SecuredTest {
    @Serializable
    data class Access(val iss: String, val aud: String, val sub: String, val exp: Long, val scope: String = "") {
        val scopes: Set<String> get() = scope.split(' ').filterTo(mutableSetOf()) { it.isNotEmpty() }
    }

    private enum class Refusal { Unauthorized, Forbidden, Unavailable }

    @OptIn(GeneratedApi::class)
    private val refusal: Output<Refusal> =
        oneOf([only(case(Status.Unauthorized), Refusal.Unauthorized), only(case(Status.Forbidden), Refusal.Forbidden), only(case(Status.ServiceUnavailable), Refusal.Unavailable)]) { it.ordinal }

    private val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
    private val me = Endpoint(GET, "me", ok(json<String>()), refusal).secured(oauth, "profile")

    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))

    @Test
    fun `an API lets in the tokens that its issuer signed`() = runTest {
        var signing = SigningKey.generate(Algorithm.ES256, kid = "2026-12")
        var published = [signing]
        var requests = 0
        var down = false
        val served = routes(Endpoint(GET, ".well-known/jwks.json", ok(json<JsonObject>())).server { jwkSet(*published.toTypedArray()) })
        val issuer: HttpHandler = { request -> requests++; if (down) Response(Status.ServiceUnavailable) else served(request) }

        fun api(attempts: Int = 10): HttpHandler {
            val keys = Jwks(HttpClient(issuer), clock = clock, attempts = attempts)
            val tokens = Jwt.verifier<Access>(keys, issuers = ["https://id.example.com"], audiences = ["api"], type = "at+jwt", clock = clock)
            val authentication = Authentication(oauth, granted = { it.scopes }, unauthenticated = { Refusal.Unauthorized }, insufficient = { Refusal.Forbidden }) { token ->
                // That the keys cannot be read says nothing about the caller.
                withError({ problem: JwtProblem -> if (problem is JwtProblem.KeysUnavailable) Refusal.Unavailable else Refusal.Unauthorized }) {
                    tokens.verify(token)
                }
            }
            return routes(me.server(authentication) { who -> who.sub })
        }

        suspend fun token(scope: String, expires: Instant = clock.instant + 5.minutes, audience: String = "api", type: String = "at+jwt", key: SigningKey = signing): String =
            Jwt.sign(Access("https://id.example.com", audience, "ada", expires.epochSeconds, scope), key, type)

        val api = api()
        suspend fun call(token: String): Either<Refusal, String> {
            val whoAmI = me.client(HttpClient(api)) { token }
            return either { whoAmI() }
        }

        assertEquals(Either.Right("ada"), call(token("profile email")))
        assertEquals(1, requests)
        // The scope that the endpoint asks for.
        assertEquals(Either.Left(Refusal.Forbidden), call(token("email")))
        // A token that is not one, that is for another API, that is another kind of token, that is over, that another key signed.
        assertEquals(Either.Left(Refusal.Unauthorized), call("not-a-token"))
        assertEquals(Either.Left(Refusal.Unauthorized), call(token("profile", audience = "another")))
        assertEquals(Either.Left(Refusal.Unauthorized), call(token("profile", type = "JWT")))
        assertEquals(Either.Left(Refusal.Unauthorized), call(token("profile", expires = clock.instant - 5.minutes)))
        assertEquals(Either.Left(Refusal.Unauthorized), call(token("profile", key = SigningKey.generate(Algorithm.ES256, kid = "2026-12"))))
        assertEquals(1, requests)
        // No token at all: the answer names the scheme.
        assertEquals(Response(Status.Unauthorized, headers = ["WWW-Authenticate" to "Bearer"]), api(Request(GET, ["me"])))

        // The issuer signs with a new key. The API finds it by itself, a minute after it last asked.
        val before = signing
        signing = SigningKey.generate(Algorithm.ES256, kid = "2027-01")
        published = [before, signing]
        clock.instant += 2.minutes
        assertEquals(Either.Right("ada"), call(token("profile")))
        assertEquals(Either.Right("ada"), call(token("profile", key = before)))
        assertEquals(2, requests)

        // An API that starts while its issuer is down does not say that its callers are not let in.
        down = true
        val started = api()
        val whoAmI = me.client(HttpClient(started)) { token("profile") }
        val unavailable: Either<Refusal, String> = either { whoAmI() }
        assertEquals(Either.Left(Refusal.Unavailable), unavailable)
        // And the API that has the keys goes on with them.
        assertEquals(Either.Right("ada"), call(token("profile")))

        // A successful lookup can confirm a missing key. An exhausted budget cannot rule out rotation.
        down = false
        val limited = api(attempts = 1)
        val next = SigningKey.generate(Algorithm.ES256, kid = "2027-02")
        val request = Request(GET, ["me"], headers = ["Authorization" to "Bearer ${token("profile", key = next)}"])
        assertEquals(Status.Unauthorized, limited(request).status)
        published = [signing, next]
        val suppressed = limited(request)
        assertEquals(Status.ServiceUnavailable, suppressed.status)
        assertNull(suppressed.headers["WWW-Authenticate"])
        clock.instant += 1.minutes
        assertEquals(Status.Ok, limited(request).status)
    }
}
