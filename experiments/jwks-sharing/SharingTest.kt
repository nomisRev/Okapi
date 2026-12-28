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
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class SharingTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
    private val joe = Joe("joe", 9999999999, true)
    private val cache = JwksCache.inMemory()
    private val shared = cache.forIssuer("https://a.example")

    @Test
    fun `a long lived verifier sees rotation and retirement by another verifier`() = runTest {
        val a = SigningKey.generate(Algorithm.ES256, kid = "a")
        val b = SigningKey.generate(Algorithm.ES256, kid = "b")
        val old = Jwt.sign(joe, a)
        val new = Jwt.sign(joe, b)
        val requests = mutableListOf<String?>()
        fun issuer(key: SigningKey, tag: String) = HttpClient { request ->
            requests.add(request.headers["If-None-Match"])
            Response(Status.Ok, ["ETag" to tag], Content(jwkSet(key).toString()))
        }
        val one = Jwks(issuer(a, "\"a\""), clock = clock, shared = shared, attempts = 2)
        val two = Jwks(issuer(b, "\"b\""), clock = clock, shared = cache.forIssuer("https://a.example"), attempts = 2)
        val first = Jwt.verifier<Joe>(one, clock = clock)
        val second = Jwt.verifier<Joe>(two, clock = clock)
        assertEquals(Either.Right(joe), first.read(old))
        assertEquals(Either.Right(joe), second.read(old))
        assertEquals(Either.Right(joe), second.read(new))
        assertEquals(Either.Right(joe), first.read(new))
        assertIs<JwtProblem.KeysUnavailable>(first.read(old).leftOrNull())
        val expected = [null, "\"a\""]
        assertEquals(expected, requests.toList())
    }

    @Test
    fun `a matching validator confirms only the triggering miss and explicit reads bypass the budget`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, key)
        val other = SigningKey.generate(Algorithm.ES256, kid = "b")
        val missing = Jwt.sign(joe, other)
        val requests = mutableListOf<String?>()
        val issuer = HttpClient { request ->
            requests.add(request.headers["If-None-Match"])
            val tag: Headers = ["ETag" to "\"a\""]
            when (requests.size) {
                1 -> Response(Status.Ok, tag, Content(jwkSet(key).toString()))
                2 -> Response(Status.NotModified, tag)
                3 -> Response(Status.ServiceUnavailable)
                else -> Response(Status.Ok, body = Content(jwkSet(other).toString()))
            }
        }
        fun keys() = Jwks(issuer, clock = clock, shared = shared, attempts = 2)
        fun fresh() = Jwt.verifier<Joe>(keys(), clock = clock)
        assertEquals(Either.Right(joe), fresh().read(token))
        assertIs<JwtProblem.UnknownKey>(fresh().read(missing).leftOrNull())
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(missing).leftOrNull())
        assertFailsWith<IllegalStateException> { keys().readOrThrow() }
        assertEquals(Either.Right(joe), fresh().read(token))
        keys().readOrThrow()
        assertEquals(Either.Right(joe), fresh().read(missing))
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(token).leftOrNull())
        val expected = [null, "\"a\"", "\"a\"", "\"a\""]
        assertEquals(expected, requests.toList())
    }

    @Test
    fun `identical key identifiers in different issuer bindings never share keys or failures`() = runTest {
        val a = SigningKey.generate(Algorithm.ES256, kid = "same")
        val b = SigningKey.generate(Algorithm.ES256, kid = "same")
        val left = Jwt.sign(joe, a)
        val right = Jwt.sign(joe, b)
        var aReads = 0
        var bReads = 0
        val first = HttpClient {
            if (++aReads == 1) Response(Status.ServiceUnavailable)
            else Response(Status.Ok, body = Content(jwkSet(a).toString()))
        }
        val second = HttpClient {
            bReads++
            Response(Status.Ok, body = Content(jwkSet(b).toString()))
        }
        fun verifier(client: HttpClient, binding: JwksCache.Binding) =
            Jwt.verifier<Joe>(Jwks(client, clock = clock, shared = binding), clock = clock)
        val other = cache.forIssuer("https://b.example")
        assertIs<JwtProblem.KeysUnavailable>(verifier(first, shared).read(left).leftOrNull())
        assertEquals(Either.Right(joe), verifier(second, other).read(right))
        assertIs<JwtProblem.KeysUnavailable>(verifier(first, shared).read(left).leftOrNull())
        clock.instant += 1.seconds
        assertEquals(Either.Right(joe), verifier(first, shared).read(left))
        assertTrue(verifier(first, shared).read(right).isLeft())
        assertTrue(verifier(second, other).read(left).isLeft())
        assertEquals(2, aReads)
        assertEquals(1, bReads)
    }

    @Test
    fun `a changed policy or endpoint cannot silently reuse or reset a slot`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, key)
        var calls = 0
        val issuer = HttpClient {
            calls++
            Response(Status.Ok, body = Content(jwkSet(key).toString()))
        }
        val keys = Jwks(issuer, clock = clock, shared = shared)
        keys.readOrThrow()
        for (different in [
            Jwks(issuer, clock = clock, shared = shared, path = "another"),
            Jwks(issuer, clock = clock, shared = shared, attempts = 12),
            Jwks(issuer, clock = clock, shared = shared, conditional = false),
            Jwks(issuer, clock = clock, shared = shared, maxAge = 7.minutes),
        ]) {
            val result = Jwt.verifier<Joe>(different, clock = clock).read(token)
            assertIs<JwtProblem.KeysUnavailable>(result.leftOrNull())
        }
        assertEquals(Either.Right(joe), Jwt.verifier<Joe>(keys, clock = clock).read(token))
        assertEquals(1, calls)
        Jwks(issuer, clock = clock).readOrThrow()
        assertEquals(2, calls)
    }
}
