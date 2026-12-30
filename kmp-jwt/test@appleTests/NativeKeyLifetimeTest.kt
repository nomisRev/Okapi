package io.github.nomisrev.jwt

import arrow.core.Either
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield

/** Apple provider operations must not outlive the objects that own their native keys. */
@OptIn(NativeRuntimeApi::class)
class NativeKeyLifetimeTest {
    private val clock = Now(Instant.fromEpochSeconds(1300819300))
    private val claims = Joe("joe", 1300819380, true)

    private suspend fun collect() {
        repeat(3) {
            GC.collect()
            yield()
        }
    }

    @Test
    fun `cached verifiers keep working after native garbage collection`() = runTest {
        for ([key, token] in [Rfc7515.A2_KEY to Rfc7515.A2_TOKEN, Rfc7515.A3_KEY to Rfc7515.A3_TOKEN]) {
            val verifier = Jwt.verifier<Joe>(Key.jwk(key), issuers = ["joe"], clock = clock)
            assertEquals(Either.Right(claims), verifier.read(token))
            collect()
            assertEquals(Either.Right(claims), verifier.read(token))
        }
    }

    @Test
    fun `imported signing keys keep working after native garbage collection`() = runTest {
        for (algorithm in [Algorithm.RS256, Algorithm.PS256, Algorithm.ES256]) {
            val key = if (algorithm == Algorithm.ES256) Rfc7515.A3_PRIVATE else Rfc7515.A2_PRIVATE
            val signer = SigningKey.jwk(key, algorithm)
            val verifier = Jwt.verifier<Joe>(signer.verifyingKey, issuers = ["joe"], clock = clock)
            assertEquals(Either.Right(claims), verifier.read(Jwt.sign(claims, signer)), algorithm.name)
            collect()
            assertEquals(Either.Right(claims), verifier.read(Jwt.sign(claims, signer)), algorithm.name)
        }
    }

    @Test
    fun `generated signing keys keep working after native garbage collection`() = runTest {
        for (algorithm in [Algorithm.RS256, Algorithm.PS256, Algorithm.ES256]) {
            val signer = SigningKey.generate(algorithm)
            val verifier = Jwt.verifier<Joe>(signer.verifyingKey, issuers = ["joe"], clock = clock)
            assertEquals(Either.Right(claims), verifier.read(Jwt.sign(claims, signer)), algorithm.name)
            collect()
            assertEquals(Either.Right(claims), verifier.read(Jwt.sign(claims, signer)), algorithm.name)
        }
    }
}
