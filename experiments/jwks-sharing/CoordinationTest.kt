package io.github.nomisrev.jwt

import arrow.core.Either
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class CoordinationTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
    private val joe = Joe("joe", 9999999999, true)
    private val binding = JwksCache.inMemory().forIssuer("issuer")
    private val entered = CompletableDeferred<Unit>()
    private val resume = CompletableDeferred<Unit>()
    private var calls = 0

    private fun keys(attempts: Int = 1, read: suspend (Int) -> Jwks.Update) = Jwks.revalidating(
        clock = clock, attempts = attempts, timeout = Duration.INFINITE,
        sharing = Jwks.Sharing(binding, "test") { error("no validator") },
    ) { read(++calls) }

    private fun verifier(keys: Jwks) = Jwt.verifier<Joe>(keys, clock = clock)

    @Test
    fun `cold readers and explicit refreshes share one attempt across independent verifiers`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        fun source() = keys {
            entered.complete(Unit)
            resume.await()
            Jwks.Update(jwkSet(key))
        }
        val owner = async { verifier(source()).read(token) }
        entered.await()
        val peers = List(15) { async(start = CoroutineStart.UNDISPATCHED) { verifier(source()).read(token) } }
        val explicit = async(start = CoroutineStart.UNDISPATCHED) { source().readOrThrow() }
        assertFalse(explicit.isCompleted)
        assertTrue(peers.none { it.isCompleted })
        resume.complete(Unit)
        explicit.await()
        assertEquals(Either.Right(joe), owner.await())
        peers.awaitAll().forEach { assertEquals(Either.Right(joe), it) }
        assertEquals(1, calls)
    }

    @Test
    fun `cancelling an owner releases the slot without spending the last credit`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        fun fresh() = verifier(keys { attempt ->
            if (attempt == 1) {
                entered.complete(Unit)
                awaitCancellation()
            }
            Jwks.Update(jwkSet(key))
        })
        val owner = async { fresh().read(token) }
        entered.await()
        val peer = async(start = CoroutineStart.UNDISPATCHED) { fresh().read(token) }
        owner.cancelAndJoin()
        assertTrue(owner.isCancelled)
        assertEquals(Either.Right(joe), peer.await())
        assertEquals(2, calls)
        assertEquals(1L, binding.open().snapshot().version.revision)
    }

    @Test
    fun `cancelling a waiter leaves the owner and the other waiters alone`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        fun fresh() = verifier(keys {
            entered.complete(Unit)
            resume.await()
            Jwks.Update(jwkSet(key))
        })
        val owner = async { fresh().read(token) }
        entered.await()
        val cancelled = async(start = CoroutineStart.UNDISPATCHED) { fresh().read(token) }
        val peer = async(start = CoroutineStart.UNDISPATCHED) { fresh().read(token) }
        cancelled.cancelAndJoin()
        assertTrue(cancelled.isCancelled)
        assertFalse(owner.isCompleted)
        resume.complete(Unit)
        assertEquals(Either.Right(joe), owner.await())
        assertEquals(Either.Right(joe), peer.await())
        assertEquals(1, calls)
    }

    @Test
    fun `a usable key can proceed until expiry while a paused owner fails`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        fun fresh() = verifier(keys { attempt ->
            if (attempt == 1) return@keys Jwks.Update(jwkSet(key))
            entered.complete(Unit)
            resume.await()
            error("offline")
        })
        assertEquals(Either.Right(joe), fresh().read(token))
        clock.instant += 5.minutes
        val owner = async { fresh().read(token) }
        entered.await()
        assertEquals(Either.Right(joe), fresh().read(token))
        clock.instant += 10.minutes
        val expired = async(start = CoroutineStart.UNDISPATCHED) { fresh().read(token) }
        assertFalse(expired.isCompleted)
        resume.complete(Unit)
        assertIs<JwtProblem.KeysUnavailable>(owner.await().leftOrNull())
        assertIs<JwtProblem.KeysUnavailable>(expired.await().leftOrNull())
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(token).leftOrNull())
        assertEquals(2, calls)
    }

    @Test
    fun `a one use answer on the last credit cannot satisfy a waiting verifier`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        fun fresh() = verifier(keys {
            entered.complete(Unit)
            resume.await()
            Jwks.Update(jwkSet(key), retain = false)
        })
        val owner = async { fresh().read(token) }
        entered.await()
        val peer = async(start = CoroutineStart.UNDISPATCHED) { fresh().read(token) }
        resume.complete(Unit)
        assertEquals(Either.Right(joe), owner.await())
        assertIs<JwtProblem.KeysUnavailable>(peer.await().leftOrNull())
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(token).leftOrNull())
        assertEquals(1, calls)
    }
}
