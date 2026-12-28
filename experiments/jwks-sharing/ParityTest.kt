package http.jwt

import arrow.core.Either
import http.*
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.JwksCache
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SigningKey
import io.github.nomisrev.jwt.jwkSet
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Run the same issuer script with one local verifier and with a fresh shared verifier for each token. */
class ParityTest {
    private val joe = Joe("joe", 9999999999, true)
    private val start = Instant.parse("2026-12-19T12:00:00Z")

    private class Issuer {
        val tags = mutableListOf<String?>()
        var response = Response(Status.ServiceUnavailable)
        val client = HttpClient { request ->
            tags.add(request.headers["If-None-Match"])
            response
        }
    }

    private enum class Outcome { Accepted, Missing, Unavailable }

    private inner class Verifiers(val clock: Now, val attempts: Int = 10) {
        val issuer = Issuer()
        private val binding = JwksCache.inMemory().forIssuer("https://a.example")
        private val local = Jwt.verifier<Joe>(Jwks(issuer.client, clock = clock, attempts = attempts), clock = clock)
        private val other = Issuer()

        suspend fun expect(token: String, outcome: Outcome) {
            other.response = issuer.response
            val keys = Jwks(other.client, clock = clock, shared = binding, attempts = attempts)
            val fresh = Jwt.verifier<Joe>(keys, clock = clock)
            for (result in [local.read(token), fresh.read(token)]) {
                when (outcome) {
                    Outcome.Accepted -> assertEquals(Either.Right(joe), result)
                    Outcome.Missing -> assertIs<JwtProblem.UnknownKey>(result.leftOrNull())
                    Outcome.Unavailable -> assertIs<JwtProblem.KeysUnavailable>(result.leftOrNull())
                }
            }
            assertEquals(issuer.tags, other.tags)
        }
    }

    @Test
    fun `a revalidation with Age survives failed refreshes up to the exact deadline`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, key)
        val missing = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "b"))
        val pair = Verifiers(clock = Now(start))
        with(pair) {
            issuer.response = Response(Status.Ok, ["ETag" to "\"a\"", "Age" to "240"], Content(jwkSet(key).toString()))
            expect(token, Outcome.Accepted)
            clock.instant = start + 59.seconds
            expect(token, Outcome.Accepted)
            assertEquals(1, issuer.tags.size)
            clock.instant = start + 60.seconds
            issuer.response = Response(Status.NotModified, ["ETag" to "\"a\"", "Age" to "840"])
            expect(token, Outcome.Accepted)
            assertEquals(2, issuer.tags.size)
            issuer.response = Response(Status.ServiceUnavailable)
            clock.instant = start + 119.seconds
            expect(token, Outcome.Accepted)
            expect(missing, Outcome.Unavailable)
            assertEquals(3, issuer.tags.size)
            clock.instant = start + 120.seconds
            expect(token, Outcome.Unavailable)
            assertEquals(4, issuer.tags.size)
        }
    }

    @Test
    fun `one use clears keys and validators but keeps the spent credits`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, key)
        val missing = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "b"))
        for (directive in ["Cache-Control" to "no-store", "Vary" to "*", "Cache-Control" to "max-age=0, must-revalidate"]) {
            with(Verifiers(clock = Now(start), attempts = 3)) {
                issuer.response = Response(Status.Ok, ["ETag" to "\"a\""], Content(jwkSet(key).toString()))
                expect(token, Outcome.Accepted)
                issuer.response = Response(Status.NotModified, ["ETag" to "\"a\"", directive])
                expect(missing, Outcome.Missing)
                issuer.response = Response(Status.Ok, [directive], Content(jwkSet(key).toString()))
                expect(token, Outcome.Accepted)
                expect(token, Outcome.Unavailable)
                val expected = [null, "\"a\"", null]
                assertEquals(expected, issuer.tags.toList())
            }
        }
    }

    @Test
    fun `a failed replacement keeps the validator until an empty set retires the key`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, key)
        val missing = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "b"))
        with(Verifiers(clock = Now(start))) {
            issuer.response = Response(Status.Ok, ["ETag" to "\"a\""], Content(jwkSet(key).toString()))
            expect(token, Outcome.Accepted)
            issuer.response = Response(Status.Ok, ["ETag" to "\"bad\""], Content("{}"))
            expect(missing, Outcome.Unavailable)
            expect(token, Outcome.Accepted)
            expect(missing, Outcome.Unavailable)
            clock.instant += 1.seconds
            issuer.response = Response(Status.Ok, ["ETag" to "\"empty\""], Content(jwkSet().toString()))
            expect(token, Outcome.Accepted)
            expect(missing, Outcome.Missing)
            issuer.response = Response(Status.NotModified, ["ETag" to "\"empty\""])
            expect(token, Outcome.Missing)
            val expected = [null, "\"a\"", "\"a\"", "\"empty\""]
            assertEquals(expected, issuer.tags.toList())
        }
    }

    @Test
    fun `a mandatory deadline applies when a second verifier cannot spend another credit`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, key)
        with(Verifiers(clock = Now(start), attempts = 1)) {
            issuer.response = Response(Status.Ok, ["Cache-Control" to "max-age=15, must-revalidate"], Content(jwkSet(key).toString()))
            expect(token, Outcome.Accepted)
            clock.instant += 15.seconds
            expect(token, Outcome.Unavailable)
            clock.instant += 45.seconds
            expect(token, Outcome.Accepted)
            assertEquals(2, issuer.tags.size)
        }
    }
}
