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

class RevalidationTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
    private val joe = Joe("joe", 9999999999, true)
    private val modified = "Sun, 06 Nov 1994 08:49:37 GMT"
    private val tag = """W/"a,b""""
    private val seen = mutableListOf<Headers>()
    private lateinit var answer: Response
    private val issuer = HttpClient { request -> seen += request.headers; answer }
    private val keys = Jwks(issuer, clock = clock)
    private val verifier = Jwt.verifier<Joe>(keys, clock = clock)

    @Test
    fun `a 304 keeps the keys and updates only the metadata that arrived`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        answer = Response(Status.Ok, ["ETag" to tag, "Last-Modified" to modified], Content(jwkSet(key).toString()))
        assertEquals(Either.Right(joe), verifier.read(token))
        clock.instant += 5.minutes
        answer = Response(Status.NotModified, ["ETag" to tag, "Cache-Control" to "max-age=60", "Content-Length" to "999999"])
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(tag, seen.last()["If-None-Match"])
        assertEquals(modified, seen.last()["If-Modified-Since"])
        assertEquals("no-cache", seen.last()["Cache-Control"])
        clock.instant += 1.minutes
        answer = Response(Status.NotModified, ["ETag" to tag])
        repeat(2) {
            assertEquals(Either.Right(joe), verifier.read(token))
            assertEquals(modified, seen.last()["If-Modified-Since"])
            clock.instant += 1.minutes
        }
        assertEquals(4, seen.size)
        val missing = SigningKey.generate(Algorithm.ES256, kid = "other")
        assertEquals(Either.Left(JwtProblem.UnknownKey("other")), verifier.read(Jwt.sign(joe, missing)))
        assertEquals(5, seen.size)
    }

    @Test
    fun `a 304 on the last attempt confirms a missing key only for callers waiting for that read`() = runTest {
        val token = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "other"))
        val shared = Jwks(HttpClient { seen += it.headers; yield(); answer }, attempts = 1, clock = clock)
        val tokens = Jwt.verifier<Joe>(shared, clock = clock)
        answer = Response(Status.Ok, ["ETag" to tag], Content(jwkSet().toString()))
        shared.readOrThrow()
        answer = Response(Status.NotModified, ["ETag" to tag])
        val replies = List(4) { async { tokens.read(token) } }.awaitAll()
        assertEquals(List(4) { Either.Left(JwtProblem.UnknownKey("other")) }, replies)
        assertIs<JwtProblem.KeysUnavailable>(tokens.read(token).leftOrNull())
        assertEquals([null, tag], seen.map { it["If-None-Match"] })
    }

    @Test
    fun `the failure retry delay protects the remaining attempt and keeps the previous validator`() = runTest {
        val first = SigningKey.generate(Algorithm.ES256, kid = "first")
        val second = SigningKey.generate(Algorithm.ES256, kid = "second")
        val old = Jwt.sign(joe, first)
        val rotated = Jwt.sign(joe, second)
        val limited = Jwks(issuer, clock = clock, attempts = 3, retry = 20.minutes, failureRetry = 2.seconds)
        val tokens = Jwt.verifier<Joe>(limited, clock = clock)
        answer = Response(Status.Ok, ["ETag" to tag], Content(jwkSet(first).toString()))
        assertEquals(Either.Right(joe), tokens.read(old))
        clock.instant += 5.minutes
        answer = Response(Status.ServiceUnavailable)
        repeat(12) { assertEquals(Either.Right(joe), tokens.read(old)) }
        clock.instant += 1.seconds
        answer = Response(Status.Ok, body = Content(jwkSet(first, second).toString()))
        assertIs<JwtProblem.KeysUnavailable>(tokens.read(rotated).leftOrNull())
        assertEquals(2, seen.size)
        clock.instant += 1.seconds
        assertEquals(Either.Right(joe), tokens.read(rotated))
        assertEquals([null, tag, tag], seen.map { it["If-None-Match"] })
    }

    @Test
    fun `a failed replacement cannot publish its validator and a full response clears old validators`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k")
        val token = Jwt.sign(joe, key)
        answer = Response(Status.Ok, ["ETag" to tag], Content(jwkSet(key).toString()))
        keys.readOrThrow()
        answer = Response(Status.Ok, ["ETag" to "\"bad\""], Content("{}"))
        assertFailsWith<IllegalStateException> { keys.readOrThrow() }
        answer = Response(Status.NotModified, ["ETag" to tag])
        keys.readOrThrow()
        assertEquals(tag, seen.last()["If-None-Match"])
        answer = Response(Status.Ok, body = Content("""{"keys":[]}"""))
        keys.readOrThrow()
        assertEquals(Either.Left(JwtProblem.UnknownKey("k")), verifier.read(token))
        assertNull(seen.last()["If-None-Match"])
    }

    @Test
    fun `an unassociated 304 cannot reset the maximum age`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k")
        val token = Jwt.sign(joe, key)
        answer = Response(Status.NotModified, ["ETag" to tag])
        assertFailsWith<IllegalStateException> { keys.readOrThrow() }
        assertEquals(1, seen.size)
        answer = Response(Status.Ok, ["ETag" to tag], Content(jwkSet(key).toString()))
        keys.readOrThrow()
        clock.instant += 15.minutes
        // A strong tag cannot confirm a previously weak tag by its opaque value alone.
        answer = Response(Status.NotModified, ["ETag" to "\"a,b\""])
        assertIs<JwtProblem.KeysUnavailable>(verifier.read(token).leftOrNull())
        assertEquals(4, seen.size)
        assertEquals(tag, seen[2]["If-None-Match"])
        assertNull(seen[3]["If-None-Match"])
        answer = Response(Status.NotModified, ["ETag" to tag])
        assertIs<JwtProblem.KeysUnavailable>(verifier.read(token).leftOrNull())
        assertEquals(4, seen.size)
        clock.instant += 1.seconds
        assertEquals(Either.Right(joe), verifier.read(token))
    }

    @Test
    fun `a date alone can validate or prompt one full read`() = runTest {
        answer = Response(Status.Ok, ["Last-Modified" to modified], Content("""{"keys":[]}"""))
        keys.readOrThrow()
        answer = Response(Status.NotModified, ["Last-Modified" to modified])
        keys.readOrThrow()
        assertEquals(modified, seen.last()["If-Modified-Since"])
        assertEquals(2, seen.size)
        var calls = 0
        val dates = Jwks(HttpClient { request ->
            calls++
            if (request.headers["If-Modified-Since"] != null) Response(Status.NotModified)
            else Response(Status.Ok, ["Last-Modified" to modified], Content("""{"keys":[]}"""))
        })
        repeat(2) { dates.readOrThrow() }
        assertEquals(3, calls)
    }

    @Test
    fun `age already spent counts on a full response and a 304`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k")
        val token = Jwt.sign(joe, key)
        val body = Content(jwkSet(key).toString())
        answer = Response(Status.Ok, ["Age" to "999999999999999999999999"], body)
        assertFailsWith<IllegalStateException> { keys.readOrThrow() }
        answer = Response(Status.Ok, ["ETag" to tag, "Date" to "Sat, 19 Dec 2026 11:45:00 GMT"], body)
        assertFailsWith<IllegalStateException> { keys.readOrThrow() }
        answer = Response(Status.Ok, ["ETag" to tag], body)
        keys.readOrThrow()
        clock.instant += 15.minutes
        answer = Response(Status.NotModified, ["ETag" to tag, "Age" to "840", "Cache-Control" to "max-age=3600"])
        assertEquals(Either.Right(joe), verifier.read(token))
        answer = Response(Status.ServiceUnavailable)
        clock.instant += 59.seconds
        assertEquals(Either.Right(joe), verifier.read(token))
        clock.instant += 1.seconds
        assertIs<JwtProblem.KeysUnavailable>(verifier.read(token).leftOrNull())
    }
}
