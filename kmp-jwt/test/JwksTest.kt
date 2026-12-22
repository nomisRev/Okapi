package io.github.nomisrev.jwt

import arrow.core.Either
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class JwksTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
    private val joe = Joe("joe", 9999999999, true)

    @Test
    fun `the keys of an issuer are read once and again for a key that is new`() = runTest {
        val first = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val second = SigningKey.generate(Algorithm.ES256, kid = "k2")
        var document = jwkSet(first).toString()
        var requests = 0
        val verifier = Jwt.verifier<Joe>(Jwks(clock = clock) { requests++; document }, clock = clock)
        assertEquals(0, requests)
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, first)))
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, first)))
        assertEquals(1, requests)

        // The issuer rotates its keys. A new `kid` right after a request is not another request.
        document = jwkSet(first, second).toString()
        val rotated = Jwt.sign(joe, second)
        assertEquals(Either.Left(JwtProblem.UnknownKey("k2")), verifier.read(rotated))
        assertEquals(1, requests)
        clock.instant += 2.minutes
        assertEquals(Either.Right(joe), verifier.read(rotated))
        assertEquals(2, requests)
        // A made-up `kid` costs at most one request every minute.
        val madeUp = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "made-up"))
        repeat(3) { assertEquals(Either.Left(JwtProblem.UnknownKey("made-up")), verifier.read(madeUp)) }
        assertEquals(2, requests)
        clock.instant += 2.minutes
        repeat(3) { assertEquals(Either.Left(JwtProblem.UnknownKey("made-up")), verifier.read(madeUp)) }
        assertEquals(3, requests)

        // A document that is old is read again, and a key that the issuer took out of it is not believed any more.
        document = jwkSet(second).toString()
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, first)))
        clock.instant += 2.hours
        assertEquals(Either.Left(JwtProblem.UnknownKey("k1")), verifier.read(Jwt.sign(joe, first)))
        assertEquals(4, requests)
    }

    @Test
    fun `the keys that are known stay in use while the issuer cannot be read`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        var down = true
        var requests = 0
        val verifier = Jwt.verifier<Joe>(Jwks(clock = clock) { requests++; if (down) error("connection refused") else jwkSet(key).toString() }, clock = clock)

        // No document was ever read: that says nothing about the token. There are no keys to go on with, so each token
        // asks again, and the first one after the issuer is back is let in.
        repeat(3) { assertEquals(Either.Left(JwtProblem.KeysUnavailable("connection refused")), verifier.read(token)) }
        assertEquals(3, requests)
        down = false
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(4, requests)

        // The document is old and cannot be read again: the keys of before verify, and it is asked for again a minute later.
        down = true
        clock.instant += 2.hours
        repeat(3) { assertEquals(Either.Right(joe), verifier.read(token)) }
        assertEquals(5, requests)
        clock.instant += 2.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(6, requests)
        down = false
        clock.instant += 2.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(7, requests)
        clock.instant += 30.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(7, requests)

        // A document that is not one is the same as none.
        for ((document, reason) in listOf("{}" to "A JWKS document has its keys under \"keys\".", "[]" to null, "<html>" to null)) {
            val broken = Jwt.verifier<Joe>(Jwks(clock = clock) { document }, clock = clock).read(token).leftOrNull()
            assertEquals(true, broken is JwtProblem.KeysUnavailable, document)
            if (reason != null) assertEquals(JwtProblem.KeysUnavailable(reason), broken)
        }
        // A document without a key that this library can use is a document: its tokens are of a key that is not known.
        assertEquals(Either.Left(JwtProblem.UnknownKey("k1")), Jwt.verifier<Joe>(Jwks(clock = clock) { """{"keys":[]}""" }, clock = clock).read(token))
    }

    @Test
    fun `callers that need the document at the same time wait for one request`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        val arrives = CompletableDeferred<String>()
        var requests = 0
        val verifier = Jwt.verifier<Joe>(Jwks(clock = clock) { requests++; arrives.await() }, clock = clock)
        val callers = List(5) { async { verifier.read(token) } }
        launch { arrives.complete(jwkSet(key).toString()) }
        assertEquals(List(5) { Either.Right(joe) }, callers.awaitAll())
        assertEquals(1, requests)
    }

    @Test
    fun `callers that wait for a request that fails are refused with it and the next caller asks again`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        val refused = CompletableDeferred<String>()
        var requests = 0
        val verifier = Jwt.verifier<Joe>(Jwks(clock = clock) { requests++; if (requests == 1) refused.await() else jwkSet(key).toString() }, clock = clock)
        val callers = List(5) { async { verifier.read(token) } }
        launch { refused.completeExceptionally(IllegalStateException("connection refused")) }
        // Not five requests one after the other, each of which a caller waits for.
        assertEquals(List(5) { Either.Left(JwtProblem.KeysUnavailable("connection refused")) }, callers.awaitAll())
        assertEquals(1, requests)
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(2, requests)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `keys that are old keep verifying while the issuer does not answer`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        var gate: CompletableDeferred<Unit>? = null
        // No timeout: on Wasm the verification waits for WebCrypto, and the time of the test jumps to a timeout meanwhile.
        val verifier = Jwt.verifier<Joe>(Jwks(timeout = Duration.INFINITE, clock = clock) { gate?.await(); jwkSet(key).toString() }, clock = clock)
        assertEquals(Either.Right(joe), verifier.read(token))

        // The keys are old and the issuer does not answer yet. The caller that found them old waits for the request,
        // and the others verify with the old keys at once.
        gate = CompletableDeferred()
        clock.instant += 2.hours
        val first = async { verifier.read(token) }
        runCurrent()
        assertEquals(List(3) { Either.Right(joe) }, List(3) { verifier.read(token) })
        assertTrue(first.isActive)
        gate.complete(Unit)
        assertEquals(Either.Right(joe), first.await())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `an issuer that does not answer is given up on after the timeout`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        var hangs = true
        val verifier = Jwt.verifier<Joe>(Jwks(timeout = 10.seconds, clock = clock) { if (hangs) awaitCancellation() else jwkSet(key).toString() }, clock = clock)
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("The document did not arrive within 10s.")), verifier.read(Jwt.sign(joe, key)))
        assertEquals(10_000L, currentTime)

        // The keys are old, and the issuer stops answering: the caller that found them old waits no longer than the timeout,
        // and keeps the keys. So does a caller with a `kid` that the keys do not have.
        hangs = false
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, key)))
        hangs = true
        clock.instant += 2.hours
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, key)))
        assertEquals(20_000L, currentTime)
        clock.instant += 2.minutes
        assertEquals(Either.Left(JwtProblem.UnknownKey("k2")), verifier.read(Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "k2"))))
        assertEquals(30_000L, currentTime)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a request that gives up by a timeout of its own is a read that failed`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        var hangs = true
        val keys = Jwks(timeout = Duration.INFINITE, clock = clock) { if (hangs) withTimeout(1.seconds) { awaitCancellation() } else jwkSet(key).toString() }
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)
        // The caller was not cancelled: it is told that the keys cannot be read, and the next one asks again.
        assertTrue(verifier.read(token).leftOrNull() is JwtProblem.KeysUnavailable)
        hangs = false
        assertEquals(Either.Right(joe), verifier.read(token))

        // A caller that is cancelled itself while the request runs is cancelled, and the next one is not held up by it.
        var waits = true
        val slow = Jwt.verifier<Joe>(Jwks(timeout = Duration.INFINITE, clock = clock) { if (waits) awaitCancellation() else jwkSet(key).toString() }, clock = clock)
        val caller = async { slow.read(token) }
        runCurrent()
        caller.cancelAndJoin()
        assertTrue(caller.isCancelled)
        waits = false
        assertEquals(Either.Right(joe), slow.read(token))
    }
}
