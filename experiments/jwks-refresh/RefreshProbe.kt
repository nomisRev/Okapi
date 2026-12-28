package http.jwt

import arrow.core.Either
import http.*
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SigningKey
import io.github.nomisrev.jwt.jwkSet
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Run in http-jwt/test in a disposable checkout. No network or sleeps. */
class RefreshProbe {
    private val start = Instant.parse("2026-12-19T12:00:00Z")
    private val joe = Joe("joe", 9999999999, true)

    @Test
    fun `a lookup for an unrelated key discovers the rotation for everyone`() = runTest {
        val a = SigningKey.generate(Algorithm.ES256, kid = "a")
        val b = SigningKey.generate(Algorithm.ES256, kid = "b")
        val missing = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "missing"))
        val old = Jwt.sign(joe, a)
        val new = Jwt.sign(joe, b)
        for (strict in [false, true]) {
            val clock = Now(start)
            val calls = mutableListOf<Int>()
            val issuer = HttpClient { request ->
                val t = (clock.instant - start).inWholeSeconds.toInt()
                calls.add(t)
                val version = if (t < 10) "\"a\"" else "\"both\""
                val headers: Headers = ["ETag" to version]
                val metadata = if (strict) headers + ("Cache-Control" to "max-age=15, must-revalidate") else headers
                if (request.headers["If-None-Match"] == version) Response(Status.NotModified, metadata)
                else Response(Status.Ok, metadata, Content((if (t < 10) jwkSet(a) else jwkSet(a, b)).toString()))
            }
            val verifier = Jwt.verifier<Joe>(Jwks(issuer, clock = clock), clock = clock)
            assertEquals(Either.Right(joe), verifier.read(old))
            for (t in 1..60) {
                clock.instant = start + t.seconds
                val miss = verifier.read(missing).leftOrNull()
                if (t <= 9 || t == 60) assertIs<JwtProblem.UnknownKey>(miss)
                else assertIs<JwtProblem.KeysUnavailable>(miss)
                if (t >= 10) {
                    if (t == 60) assertEquals(Either.Right(joe), verifier.read(new))
                    else assertIs<JwtProblem.KeysUnavailable>(verifier.read(new).leftOrNull())
                }
                if (strict && t in 24..59) assertIs<JwtProblem.KeysUnavailable>(verifier.read(old).leftOrNull())
                else assertEquals(Either.Right(joe), verifier.read(old))
            }
            assertEquals((0..9).toList() + 60, calls)
        }
    }

    @Test
    fun `failed lookups never extend the lifetime and recovery can wait for a refill`() = runTest {
        val a = SigningKey.generate(Algorithm.ES256, kid = "a")
        val b = SigningKey.generate(Algorithm.ES256, kid = "b")
        val old = Jwt.sign(joe, a)
        val new = Jwt.sign(joe, b)
        val missing = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "missing"))
        val clock = Now(start)
        val calls = mutableListOf<Int>()
        val issuer = HttpClient {
            val t = (clock.instant - start).inWholeSeconds.toInt()
            calls.add(t)
            when {
                t < 8 -> Response(Status.Ok, body = Content(jwkSet(a).toString()))
                t < 907 -> Response(Status.ServiceUnavailable)
                else -> Response(Status.Ok, body = Content(jwkSet(b).toString()))
            }
        }
        val verifier = Jwt.verifier<Joe>(Jwks(issuer, clock = clock), clock = clock)
        assertEquals(Either.Right(joe), verifier.read(old))
        for (t in 1..960) {
            clock.instant = start + t.seconds
            verifier.read(missing)
            when (t) {
                906 -> assertEquals(Either.Right(joe), verifier.read(old))
                907, 959 -> {
                    assertIs<JwtProblem.KeysUnavailable>(verifier.read(old).leftOrNull())
                    assertIs<JwtProblem.KeysUnavailable>(verifier.read(new).leftOrNull())
                }
                960 -> assertEquals(Either.Right(joe), verifier.read(new))
            }
        }
        assertEquals((0..9).toList() + (60..960 step 60), calls)
    }

    @Test
    fun `a short mandatory lifetime needs a matching refill rate`() = runTest {
        val a = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, a)
        val missing = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "missing"))
        val body = jwkSet(a).toString()
        val headers: Headers = ["Cache-Control" to "max-age=15, must-revalidate"]
        for (retry in [60, 15]) {
            val clock = Now(start)
            var reads = 0
            var unavailable = 0
            val issuer = HttpClient {
                reads++
                Response(Status.Ok, headers, Content(body))
            }
            val keys = Jwks(issuer, retry = retry.seconds, clock = clock)
            val verifier = Jwt.verifier<Joe>(keys, clock = clock)
            assertEquals(Either.Right(joe), verifier.read(token))
            for (t in 1 until 1200) {
                clock.instant = start + t.seconds
                verifier.read(missing)
                val result = verifier.read(token)
                if (result.leftOrNull() is JwtProblem.KeysUnavailable) unavailable++
                else assertEquals(Either.Right(joe), result)
            }
            assertEquals(if (retry == 60) 29 else 89, reads)
            assertEquals(if (retry == 60) 891 else 0, unavailable)
        }
    }
}
