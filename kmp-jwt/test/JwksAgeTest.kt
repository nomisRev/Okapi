package io.github.nomisrev.jwt

import arrow.core.Either
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class JwksAgeTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
    private val joe = Joe("joe", 9999999999, true)

    @Test
    fun `the maximum age is positive and at least the refresh interval`() {
        assertFailsWith<IllegalArgumentException> { Jwks(refresh = (-1).minutes) { "" } }
        assertFailsWith<IllegalArgumentException> { Jwks(refresh = Duration.ZERO, maxAge = Duration.ZERO) { "" } }
        assertFailsWith<IllegalArgumentException> { Jwks(refresh = 5.minutes, maxAge = 4.minutes) { "" } }
        Jwks(refresh = Duration.INFINITE, maxAge = Duration.INFINITE) { "" }
    }

    @Test
    fun `the age starts when the document arrives and only a successful read resets it`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        var requests = 0
        var down = false
        val keys = Jwks(clock = clock) {
            requests++
            if (down) error("connection refused")
            clock.instant += 1.minutes
            jwkSet(key).toString()
        }
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)
        assertEquals(Either.Right(joe), verifier.read(token))
        down = true
        clock.instant += 5.minutes - 1.nanoseconds
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(1, requests)
        clock.instant += 1.nanoseconds
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(2, requests)
        clock.instant += 10.minutes - 1.nanoseconds
        assertEquals(Either.Right(joe), verifier.read(token))
        // The retry delay outlasts the remaining grace. It cannot extend the key's lifetime.
        clock.instant += 1.nanoseconds
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("connection refused")), verifier.read(token))
        assertEquals(3, requests)
        down = false
        clock.instant += 1.seconds - 1.nanoseconds
        repeat(2) { assertEquals(Either.Right(joe), verifier.read(token)) }
        assertEquals(4, requests)
    }

    @Test
    fun `equal refresh and maximum age give no grace on a failed read`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        var down = false
        val keys = Jwks(refresh = 5.minutes, maxAge = 5.minutes, clock = clock) {
            if (down) error("connection refused") else jwkSet(key).toString()
        }
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)
        assertEquals(Either.Right(joe), verifier.read(token))
        down = true
        clock.instant += 5.minutes
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("connection refused")), verifier.read(token))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `when the keys expire during a refresh every caller needs its answer`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        for (result in [JwtProblem.KeysUnavailable("connection refused"), JwtProblem.UnknownKey("k1")]) {
            val arrives = CompletableDeferred<String>()
            var requests = 0
            val keys = Jwks(timeout = Duration.INFINITE, clock = clock) {
                requests++
                if (requests == 1) jwkSet(key).toString() else arrives.await()
            }
            val verifier = Jwt.verifier<Joe>(keys, clock = clock)
            assertEquals(Either.Right(joe), verifier.read(token))
            clock.instant += 5.minutes
            val first = async { verifier.read(token) }
            runCurrent()
            assertEquals(2, requests)
            clock.instant += 10.minutes
            val others = List(3) { async { verifier.read(token) } }
            runCurrent()
            assertTrue(others.all { it.isActive })
            if (result is JwtProblem.KeysUnavailable) arrives.completeExceptionally(IllegalStateException(result.reason))
            else arrives.complete("""{"keys":[]}""")
            assertEquals(Either.Left(result), first.await())
            assertEquals(List(3) { Either.Left(result) }, others.awaitAll())
            assertEquals(2, requests)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `expired keys with no attempts left wait for a read by the application`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        val arrives = CompletableDeferred<String>()
        var requests = 0
        val keys = Jwks(attempts = 2, retry = Duration.INFINITE, clock = clock) {
            requests++
            if (requests <= 2) jwkSet(key).toString() else arrives.await()
        }
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)
        assertEquals(Either.Right(joe), verifier.read(token))
        clock.instant += 5.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        clock.instant += 5.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(2, requests)
        clock.instant += 10.minutes
        assertTrue(verifier.read(token).leftOrNull() is JwtProblem.KeysUnavailable)
        assertEquals(2, requests)

        // A cancelled read leaves the same expired keys and no attempt for the waiting caller.
        val cancelled = async { keys.readOrThrow() }
        runCurrent()
        val refused = async { verifier.read(token) }
        runCurrent()
        assertTrue(refused.isActive)
        cancelled.cancelAndJoin()
        assertTrue(refused.await().leftOrNull() is JwtProblem.KeysUnavailable)
        assertEquals(3, requests)

        val read = async { keys.readOrThrow() }
        runCurrent()
        val waiting = async { verifier.read(token) }
        runCurrent()
        assertTrue(waiting.isActive)
        arrives.complete(jwkSet(key).toString())
        read.await()
        assertEquals(Either.Right(joe), waiting.await())
        assertEquals(4, requests)
    }
}
