package http.jwt

import arrow.core.Either
import http.*
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.JwksCache
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SigningKey
import io.github.nomisrev.jwt.jwkSet
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Instant

class HttpOverlapTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
    private val joe = Joe("joe", 9999999999, true)
    private val shared = JwksCache.inMemory().forIssuer("https://a.example")
    private val entered = CompletableDeferred<Unit>()
    private val resume = CompletableDeferred<Unit>()

    @Test
    fun `only callers overlapping the final conditional read share its confirmed miss`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, key)
        val missing = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "b"))
        val tag: Headers = ["ETag" to "\"a\""]
        var calls = 0
        val issuer = HttpClient { request ->
            if (++calls == 1) Response(Status.Ok, tag, Content(jwkSet(key).toString()))
            else {
                assertEquals("\"a\"", request.headers["If-None-Match"])
                entered.complete(Unit)
                resume.await()
                Response(Status.NotModified, tag)
            }
        }
        // The gate controls the delay. runTest can advance virtual time while WebCrypto verifies the warm hit.
        fun fresh() = Jwt.verifier<Joe>(
            Jwks(issuer, clock = clock, shared = shared, attempts = 2, timeout = Duration.INFINITE), clock = clock,
        )
        assertEquals(Either.Right(joe), fresh().read(token))
        val owner = async { fresh().read(missing) }
        entered.await()
        val peers = List(7) { async(start = CoroutineStart.UNDISPATCHED) { fresh().read(missing) } }
        assertEquals(Either.Right(joe), fresh().read(token))
        assertFalse(owner.isCompleted)
        assertTrue(peers.none { it.isCompleted })
        resume.complete(Unit)
        assertIs<JwtProblem.UnknownKey>(owner.await().leftOrNull())
        peers.awaitAll().forEach { assertIs<JwtProblem.UnknownKey>(it.leftOrNull()) }
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(missing).leftOrNull())
        assertEquals(2, calls)
    }

    @Test
    fun `an exhausted caller joins an explicit refresh without spending another credit`() = runTest {
        val a = SigningKey.generate(Algorithm.ES256, kid = "a")
        val b = SigningKey.generate(Algorithm.ES256, kid = "b")
        val old = Jwt.sign(joe, a)
        val rotated = Jwt.sign(joe, b)
        var calls = 0
        val issuer = HttpClient {
            if (++calls == 1) Response(Status.Ok, body = Content(jwkSet(a).toString()))
            else {
                entered.complete(Unit)
                resume.await()
                Response(Status.Ok, body = Content(jwkSet(b).toString()))
            }
        }
        fun keys() = Jwks(issuer, clock = clock, shared = shared, attempts = 1)
        fun fresh() = Jwt.verifier<Joe>(keys(), clock = clock)
        assertEquals(Either.Right(joe), fresh().read(old))
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(rotated).leftOrNull())
        val owner = async { keys().readOrThrow() }
        entered.await()
        val peer = async(start = CoroutineStart.UNDISPATCHED) { fresh().read(rotated) }
        assertFalse(peer.isCompleted)
        resume.complete(Unit)
        owner.await()
        assertEquals(Either.Right(joe), peer.await())
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(old).leftOrNull())
        assertEquals(2, calls)
    }
}
