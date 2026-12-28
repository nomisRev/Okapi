package http.jwt

import arrow.core.Either
import http.*
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SigningKey
import io.github.nomisrev.jwt.jwkSet
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class KeyLifetimeTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
    private val joe = Joe("joe", 9999999999, true)

    @Test
    fun `a response marked for one use cannot supply waiting callers or a later validator`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        for (directive in ["Cache-Control" to "No-Store", "Vary" to "*", "Cache-Control" to "must-revalidate, max-age=0"]) {
            val requests = mutableListOf<Headers>()
            val issuer = HttpClient { request ->
                requests += request.headers
                yield()
                val headers: Headers = ["ETag" to "\"old\""]
                val sent = if (requests.size == 1) headers else headers + directive
                Response(Status.Ok, sent, Content(jwkSet(key).toString()))
            }
            val keys = Jwks(issuer, clock = clock, attempts = 3)
            keys.readOrThrow()
            clock.instant += 15.minutes
            val verifier = Jwt.verifier<Joe>(keys, clock = clock)
            val replies = List(4) { async { verifier.read(token) } }.awaitAll()
            assertEquals(3, replies.count { it == Either.Right(joe) })
            assertEquals(1, replies.count { it.leftOrNull() is JwtProblem.KeysUnavailable })
            assertEquals([null, "\"old\"", null, null], requests.map { it["If-None-Match"] })
        }
    }

    @Test
    fun `a mandatory refresh cannot fall back to stale keys even with no attempts left`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        var calls = 0
        val issuer = HttpClient {
            calls++
            if (calls > 1) Response(Status.ServiceUnavailable)
            else Response(Status.Ok, ["Cache-Control" to "private, max-age=\"60\"", "Cache-Control" to "Must-Revalidate",
                "Expires" to "Sat, 19 Dec 2026 13:00:00 GMT"], Content(jwkSet(key).toString()))
        }
        val keys = Jwks(issuer, clock = clock, attempts = 2, retry = 20.minutes)
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)
        assertEquals(Either.Right(joe), verifier.read(token))
        clock.instant += 59.seconds
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(1, calls)
        clock.instant += 1.seconds
        repeat(2) { assertIs<JwtProblem.KeysUnavailable>(verifier.read(token).leftOrNull()) }
        assertEquals(2, calls)
    }

    @Test
    fun `the response delay consumes part of the lifetime`() = runTest {
        val issuer = HttpClient {
            clock.instant += 2.seconds
            Response(Status.Ok, ["Age" to "898"], Content("""{"keys":[]}"""))
        }
        assertFailsWith<IllegalStateException> { Jwks(issuer, clock = clock).readOrThrow() }
    }

    @Test
    fun `no-cache keeps the application lifetime and simple requests omit conditional headers`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        val requests = mutableListOf<Headers>()
        val issuer = HttpClient {
            requests += it.headers
            Response(Status.Ok, ["Cache-Control" to "no-cache", "ETag" to "\"v1\""], Content(jwkSet(key).toString()))
        }
        val verifier = Jwt.verifier<Joe>(Jwks(issuer, clock = clock, conditional = false), clock = clock)
        repeat(12) { assertEquals(Either.Right(joe), verifier.read(token)) }
        assertEquals(1, requests.size)
        clock.instant += 5.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(2, requests.size)
        assertEquals(requests.first(), requests.last())
        assertNull(requests.last()["If-None-Match"])
        assertNull(requests.last()["Cache-Control"])
    }

    @Test
    fun `all three HTTP dates give the same expiry`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        val requests = mutableListOf<Headers>()
        val issuer = HttpClient {
            requests += it.headers
            Response(Status.Ok, ["Date" to "Saturday, 19-Dec-26 12:00:00 GMT",
                "Expires" to "Sat Dec 19 12:02:00 2026"], Content(jwkSet(key).toString()))
        }
        val verifier = Jwt.verifier<Joe>(Jwks(issuer, clock = clock), clock = clock)
        assertEquals(Either.Right(joe), verifier.read(token))
        clock.instant += 2.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(2, requests.size)
        assertEquals(Instant.parse("1994-11-06T08:49:37Z"), httpDate("Sunday, 06-Nov-94 08:49:37 GMT", clock.instant))
        assertEquals(clock.instant, httpDate("Sat, 19 Dec 2026 12:02:00 GMT", clock.instant))
        assertNull(httpDate("invalid", clock.instant))
    }
}
