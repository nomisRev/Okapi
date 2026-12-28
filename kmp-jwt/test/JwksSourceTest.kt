package io.github.nomisrev.jwt

import arrow.core.Either
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class JwksSourceTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))

    @Test
    fun `a confirmation needs keys and cannot extend the application limit`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256)
        val joe = Joe("joe", 9999999999, true)
        val token = Jwt.sign(joe, key)
        var calls = 0
        val keys = Jwks.revalidating(clock = clock) {
            when (++calls) {
                1 -> Jwks.Update(null)
                2 -> Jwks.Update(jwkSet(key))
                3 -> Jwks.Update(null, validatedAt = clock.now() - 14.minutes, validFor = 60.minutes)
                else -> error("issuer offline")
            }
        }
        assertFailsWith<IllegalStateException> { keys.readOrThrow() }
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)
        assertIs<JwtProblem.KeysUnavailable>(verifier.read(token).leftOrNull())
        assertEquals(1, calls)
        clock.instant += 1.seconds
        assertEquals(Either.Right(joe), verifier.read(token))
        clock.instant += 15.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        clock.instant += 1.minutes
        assertIs<JwtProblem.KeysUnavailable>(verifier.read(token).leftOrNull())
        assertEquals(4, calls)
    }

    @Test
    fun `a cancelled or rejected read keeps the previous source`() = runTest {
        val entered = CompletableDeferred<Unit>()
        var attempts = 0
        val next = Jwks.Source {
            when (++attempts) {
                1 -> { entered.complete(Unit); awaitCancellation() }
                2 -> Jwks.Update(null, validatedAt = clock.now() - 15.minutes)
                else -> Jwks.Update(null)
            }
        }
        var first = 0
        val keys = Jwks.revalidating(clock = clock, timeout = Duration.INFINITE) {
            first++
            Jwks.Update(jwkSet(), next)
        }
        keys.readOrThrow()
        val cancelled = async { keys.readOrThrow() }
        entered.await()
        cancelled.cancelAndJoin()
        assertFailsWith<IllegalStateException> { keys.readOrThrow() }
        keys.readOrThrow()
        assertEquals(1, first)
        assertEquals(3, attempts)
    }
}
