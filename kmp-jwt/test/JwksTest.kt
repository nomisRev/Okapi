package io.github.nomisrev.jwt

import arrow.core.Either
import arrow.core.raise.either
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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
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

        // The issuer rotates its keys: the first token of the new key reads them again, and is let in.
        document = jwkSet(first, second).toString()
        val rotated = Jwt.sign(joe, second)
        repeat(2) { assertEquals(Either.Right(joe), verifier.read(rotated)) }
        assertEquals(2, requests)

        // A document that is old is read again, and a key that the issuer took out of it is not believed any more.
        document = jwkSet(second).toString()
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, first)))
        assertEquals(2, requests)
        clock.instant += 2.hours
        assertEquals(Either.Left(JwtProblem.UnknownKey("k1")), verifier.read(Jwt.sign(joe, first)))
        assertEquals(3, requests)
    }

    @Test
    fun `made-up kids cost the attempts and then one request every retry`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val madeUp = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "made-up"))
        var requests = 0
        val verifier = Jwt.verifier<Joe>(Jwks(attempts = 3, clock = clock) { requests++; jwkSet(key).toString() }, clock = clock)
        suspend fun misses(confirmed: Int) {
            repeat(confirmed) { assertEquals(Either.Left(JwtProblem.UnknownKey("made-up")), verifier.read(madeUp)) }
            repeat(5 - confirmed) { assertIs<JwtProblem.KeysUnavailable>(verifier.read(madeUp).leftOrNull()) }
        }
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, key)))
        assertEquals(1, requests)

        // The two reads that are left go to the first two tokens, and after them the issuer is not asked.
        misses(2)
        assertEquals(3, requests)
        // One read comes back every minute.
        clock.instant += 1.minutes
        misses(1)
        assertEquals(4, requests)
        // Two and a half minutes are two reads, and the half minute counts for the next one.
        clock.instant += 150.seconds
        misses(2)
        assertEquals(6, requests)
        clock.instant += 30.seconds
        misses(1)
        assertEquals(7, requests)
        // No more than the attempts are kept, however long nobody asked.
        clock.instant += 50.minutes
        misses(3)
        assertEquals(10, requests)
        // The tokens of the key that is known are let in all the while, without a request.
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, key)))
        assertEquals(10, requests)

        assertFailsWith<IllegalArgumentException> { Jwks(attempts = 0) { "" } }
        assertFailsWith<IllegalArgumentException> { Jwks(failureRetry = (-1).milliseconds) { "" } }
    }

    @Test
    fun `a token of a new key is not called unknown while the keys cannot be read`() = runTest {
        val old = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val new = SigningKey.generate(Algorithm.ES256, kid = "k2")
        var document = jwkSet(old).toString()
        var down = false
        var requests = 0
        val verifier = Jwt.verifier<Joe>(Jwks(clock = clock) { requests++; if (down) error("connection refused") else document }, clock = clock)
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, old)))

        // The issuer rotates its keys, and one request to it fails. That says nothing about the token of the new key.
        document = jwkSet(old, new).toString()
        down = true
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("connection refused")), verifier.read(Jwt.sign(joe, new)))
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, old)))
        assertEquals(2, requests)
        // The next token of it asks again once the retry delay has passed.
        down = false
        clock.instant += 1.seconds
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, new)))
        assertEquals(3, requests)
        // With the keys read, a `kid` that they do not have is of a key that is not known.
        assertEquals(Either.Left(JwtProblem.UnknownKey("made-up")), verifier.read(Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "made-up"))))
    }

    @Test
    fun `keys without a kid are not read again for a token that names one`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val document = buildJsonObject { putJsonArray("keys") { add(JsonObject(key.jwk!!.filterKeys { it != "kid" })) } }.toString()
        var requests = 0
        val verifier = Jwt.verifier<Joe>(Jwks(clock = clock) { requests++; document }, clock = clock)
        // The `kid` is a hint (RFC 7515, 4.1.4), and these keys have none to compare it with: the token is tried with them.
        repeat(4) {
            assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, key)))
            clock.instant += 1.minutes
        }
        assertEquals(1, requests)
    }

    @Test
    fun `an unnamed key can still verify during a blocked or failed refresh of a mixed set`() = runTest {
        val named = SigningKey.generate(Algorithm.ES256, kid = "first")
        val other = SigningKey.generate(Algorithm.ES256, kid = "other")
        val token = Jwt.sign(joe, other)
        val rotated = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "new"))
        val document = buildJsonObject {
            putJsonArray("keys") {
                add(named.jwk!!)
                add(JsonObject(other.jwk!!.filterKeys { it != "kid" }))
            }
        }.toString()
        var requests = 0
        val keys = Jwks(attempts = 1, clock = clock) {
            if (++requests > 1) error("issuer down") else document
        }
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)
        // The key ID is a hint. An unsuccessful refresh cannot rule out a newly published key.
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(Either.Right(joe), verifier.read(token))
        assertIs<JwtProblem.KeysUnavailable>(verifier.read(rotated).leftOrNull())
        val differentAlgorithm = Jwt.sign(joe, SigningKey.secret(Algorithm.HS256, ByteArray(32), kid = "new"))
        assertIs<JwtProblem.KeysUnavailable>(verifier.read(differentAlgorithm).leftOrNull())
        val restricted = Jwt.verifier<Joe>(keys, algorithms = [Algorithm.ES256], clock = clock)
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("HS256")), restricted.read(differentAlgorithm))
        assertEquals(1, requests)
        clock.instant += 1.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("issuer down")), verifier.read(rotated))
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, named)))
        val wrong = SigningKey.generate(Algorithm.ES256, kid = "first")
        assertEquals(Either.Left(JwtProblem.BadSignature), verifier.read(Jwt.sign(joe, wrong)))
        val expired = Jwt.sign(Joe("joe", 1, true), other)
        assertIs<JwtProblem.Expired>(verifier.read(expired).leftOrNull())
        assertEquals(2, requests)
        clock.instant += 14.minutes
        assertIs<JwtProblem.KeysUnavailable>(verifier.read(token).leftOrNull())
    }

    @Test
    fun `disabling the failure delay allows a retry even if the clock moves back`() = runTest {
        var calls = 0
        val keys = Jwks(failureRetry = Duration.ZERO, clock = clock) {
            if (++calls == 1) error("issuer down")
            jwkSet().toString()
        }
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)
        val token = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "k1"))
        assertIs<JwtProblem.KeysUnavailable>(verifier.read(token).leftOrNull())
        clock.instant -= 1.seconds
        assertEquals(Either.Left(JwtProblem.UnknownKey("k1")), verifier.read(token))
        assertEquals(2, calls)
    }

    @Test
    fun `with an infinite maximum age known keys stay in use while the issuer cannot be read`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        var down = true
        var requests = 0
        val keys = Jwks(refresh = 1.hours, maxAge = Duration.INFINITE, attempts = 4, clock = clock, failureRetry = Duration.ZERO) {
            requests++
            if (down) error("connection refused") else jwkSet(key).toString()
        }
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)

        // No document was ever read: that says nothing about the token. There are no keys to go on with, so each token
        // asks again, for as long as there are attempts.
        repeat(6) { assertEquals(Either.Left(JwtProblem.KeysUnavailable("connection refused")), verifier.read(token)) }
        assertEquals(4, requests)
        // One attempt comes back a minute later, and the first token after it is let in: the issuer is there again.
        down = false
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("connection refused")), verifier.read(token))
        clock.instant += 1.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(5, requests)

        // The document is old and cannot be read again: the keys of before verify, and the attempts go to asking again.
        down = true
        clock.instant += 2.hours
        repeat(6) { assertEquals(Either.Right(joe), verifier.read(token)) }
        assertEquals(9, requests)
        clock.instant += 1.minutes
        repeat(2) { assertEquals(Either.Right(joe), verifier.read(token)) }
        assertEquals(10, requests)
        down = false
        clock.instant += 1.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(11, requests)
        clock.instant += 30.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(11, requests)

        // A document that is not one is the same as none.
        for ([document, reason] in ["{}" to "A JWKS document has its keys under \"keys\".", "[]" to null, "<html>" to null]) {
            val broken = Jwt.verifier<Joe>(Jwks(clock = clock) { document }, clock = clock).read(token).leftOrNull()
            assertEquals(true, broken is JwtProblem.KeysUnavailable, document)
            if (reason != null) assertEquals(JwtProblem.KeysUnavailable(reason), broken)
        }
        // A document without a key that this library can use is a document: its tokens are of a key that is not known.
        assertEquals(Either.Left(JwtProblem.UnknownKey("k1")), Jwt.verifier<Joe>(Jwks(clock = clock) { """{"keys":[]}""" }, clock = clock).read(token))
    }

    @Test
    fun `the keys are read when the application asks and not only when a token does`() = runTest {
        val first = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val second = SigningKey.generate(Algorithm.ES256, kid = "k2")
        var document = jwkSet(first).toString()
        var down = false
        var requests = 0
        val keys = Jwks(attempts = 1, clock = clock) { requests++; if (down) error("connection refused") else document }
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)
        suspend fun read(): Either<JwtProblem.KeysUnavailable, Unit> = either { keys.read() }

        // Before a token arrives: the first one does not wait for the issuer.
        assertEquals(Either.Right(Unit), read())
        assertEquals(1, requests)
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, first)))
        assertEquals(1, requests)

        // Every call is a request, whatever the age of the keys: a key that was rotated in is there before its first token.
        document = jwkSet(first, second).toString()
        assertEquals(Either.Right(Unit), read())
        assertEquals(2, requests)
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, second)))
        assertEquals(2, requests)

        // A read that fails says why, and the keys that were known stay in use.
        down = true
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("connection refused")), read())
        assertEquals("The keys cannot be read: connection refused", assertFailsWith<IllegalStateException> { keys.readOrThrow() }.message)
        assertEquals(4, requests)
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, first)))
        assertEquals(4, requests)

        // None of these was one of the attempts: the one that there is still goes to a token with a `kid` that is not known.
        down = false
        keys.readOrThrow()
        val madeUp = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "made-up"))
        assertEquals(Either.Left(JwtProblem.UnknownKey("made-up")), verifier.read(madeUp))
        repeat(2) { assertIs<JwtProblem.KeysUnavailable>(verifier.read(madeUp).leftOrNull()) }
        assertEquals(6, requests)
        // And with no attempt left, the application still reads.
        keys.readOrThrow()
        assertEquals(7, requests)
    }

    @Test
    fun `a read of the application and a token at the same time are one request`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val arrives = CompletableDeferred<String>()
        var requests = 0
        val keys = Jwks(clock = clock) { requests++; arrives.await() }
        val verifier = Jwt.verifier<Joe>(keys, clock = clock)
        val token = async { verifier.read(Jwt.sign(joe, key)) }
        val reads = List(2) { async { either<JwtProblem.KeysUnavailable, Unit> { keys.read() } } }
        launch { arrives.complete(jwkSet(key).toString()) }
        assertEquals(Either.Right(joe), token.await())
        assertEquals(List(2) { Either.Right(Unit) }, reads.awaitAll())
        assertEquals(1, requests)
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
    fun `a failed read is shared with its waiters and for one second after it ends`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        val refused = CompletableDeferred<String>()
        var requests = 0
        val verifier = Jwt.verifier<Joe>(Jwks(clock = clock) { requests++; if (requests == 1) refused.await() else jwkSet(key).toString() }, clock = clock)
        val callers = List(5) { async { verifier.read(token) } }
        launch {
            clock.instant += 3.seconds
            refused.completeExceptionally(IllegalStateException("connection refused"))
        }
        val failure = Either.Left(JwtProblem.KeysUnavailable("connection refused"))
        assertEquals(List(5) { failure }, callers.awaitAll())
        clock.instant += 999.milliseconds
        assertEquals(failure, verifier.read(token))
        assertEquals(1, requests)
        clock.instant += 1.milliseconds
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
        clock.instant += 5.minutes
        val first = async { verifier.read(token) }
        runCurrent()
        assertEquals(List(3) { Either.Right(joe) }, List(3) { verifier.read(token) })
        assertTrue(first.isActive)
        gate.complete(Unit)
        assertEquals(Either.Right(joe), first.await())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a read of the application gives up after the timeout too`() = runTest {
        val keys = Jwks(clock = clock) { awaitCancellation() }
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("The document did not arrive within 10s.")), either<JwtProblem.KeysUnavailable, Unit> { keys.read() })
        assertEquals(10_000L, currentTime)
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
        // and keeps the keys. A caller with a `kid` that the keys do not have waits as long, and is told that they cannot be read.
        hangs = false
        clock.instant += 1.seconds
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, key)))
        hangs = true
        clock.instant += 5.minutes
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, key)))
        assertEquals(20_000L, currentTime)
        clock.instant += 2.minutes
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("The document did not arrive within 10s.")), verifier.read(Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "k2"))))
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
        // The request timed out. Its failure suppresses a retry for the same delay as other failures.
        assertTrue(verifier.read(token).leftOrNull() is JwtProblem.KeysUnavailable)
        hangs = false
        assertTrue(verifier.read(token).leftOrNull() is JwtProblem.KeysUnavailable)
        clock.instant += 1.seconds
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
