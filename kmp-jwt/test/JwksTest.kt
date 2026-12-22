package io.github.nomisrev.jwt

import arrow.core.Either
import arrow.core.raise.either
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
        val verifier = Jwt.verifier<Joe>(JwksOrThrow(clock = clock) { requests++; document }, clock = clock)
        // The keys are there before a token arrives.
        assertEquals(1, requests)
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
        var down = false
        var requests = 0
        val verifier = Jwt.verifier<Joe>(JwksOrThrow(clock = clock) { requests++; if (down) error("connection refused") else jwkSet(key).toString() }, clock = clock)
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(1, requests)

        // The document is old and cannot be read again: the keys of before verify, and it is asked for again a minute later.
        down = true
        clock.instant += 2.hours
        repeat(3) { assertEquals(Either.Right(joe), verifier.read(token)) }
        assertEquals(2, requests)
        clock.instant += 2.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(3, requests)
        down = false
        clock.instant += 2.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(4, requests)
        clock.instant += 30.minutes
        assertEquals(Either.Right(joe), verifier.read(token))
        assertEquals(4, requests)
    }

    @Test
    fun `a first read that fails hands out no keys`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        // The reason is raised, for the caller to decide what a start without keys is.
        var requests = 0
        val refused: Either<JwtProblem.KeysUnavailable, Jwks> = either { Jwks(clock = clock) { requests++; error("connection refused") } }
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("connection refused")), refused)
        assertEquals(1, requests)
        // Where that ends the program anyway, it is thrown.
        assertEquals("The keys cannot be read: connection refused", assertFailsWith<IllegalStateException> { JwksOrThrow(clock = clock) { error("connection refused") } }.message)

        // A document that is not one is the same as none.
        for ((document, reason) in listOf("{}" to "A JWKS document has its keys under \"keys\".", "[]" to null, "<html>" to null)) {
            val broken = either<JwtProblem.KeysUnavailable, Jwks> { Jwks(clock = clock) { document } }.leftOrNull()
            assertEquals(true, broken != null, document)
            if (reason != null) assertEquals(JwtProblem.KeysUnavailable(reason), broken)
        }
        // A document without a key that this library can use is a document: its tokens are of a key that is not known.
        val none = Jwt.verifier<Joe>(JwksOrThrow(clock = clock) { """{"keys":[]}""" }, clock = clock)
        assertEquals(Either.Left(JwtProblem.UnknownKey("k1")), none.read(Jwt.sign(joe, key)))
    }

    @Test
    fun `callers that need the document at the same time wait for one request`() = runTest {
        val old = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val new = SigningKey.generate(Algorithm.ES256, kid = "k2")
        var arrives: CompletableDeferred<String>? = null
        var requests = 0
        val verifier = Jwt.verifier<Joe>(JwksOrThrow(clock = clock) { requests++; arrives?.await() ?: jwkSet(old).toString() }, clock = clock)
        assertEquals(1, requests)

        // The issuer signs with a new key, and five tokens of it arrive at the same moment.
        val rotated = CompletableDeferred<String>()
        arrives = rotated
        clock.instant += 2.minutes
        val token = Jwt.sign(joe, new)
        val callers = List(5) { async { verifier.read(token) } }
        launch { rotated.complete(jwkSet(old, new).toString()) }
        assertEquals(List(5) { Either.Right(joe) }, callers.awaitAll())
        assertEquals(2, requests)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `keys that are old keep verifying while the issuer does not answer`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val token = Jwt.sign(joe, key)
        var gate: CompletableDeferred<Unit>? = null
        // No timeout: on Wasm the verification waits for WebCrypto, and the time of the test jumps to a timeout meanwhile.
        val verifier = Jwt.verifier<Joe>(JwksOrThrow(timeout = Duration.INFINITE, clock = clock) { gate?.await(); jwkSet(key).toString() }, clock = clock)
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
        val fetch: suspend () -> String = { if (hangs) awaitCancellation() else jwkSet(key).toString() }
        // At the start: nothing is handed out.
        val late: Either<JwtProblem.KeysUnavailable, Jwks> = either { Jwks(timeout = 10.seconds, clock = clock, fetch = fetch) }
        assertEquals(Either.Left(JwtProblem.KeysUnavailable("The document did not arrive within 10s.")), late)
        assertEquals(10_000L, currentTime)

        // The keys are old, and the issuer stops answering: the caller that found them old waits no longer than the timeout,
        // and keeps the keys. So does a caller with a `kid` that the keys do not have.
        hangs = false
        val verifier = Jwt.verifier<Joe>(JwksOrThrow(timeout = 10.seconds, clock = clock, fetch = fetch), clock = clock)
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, key)))
        hangs = true
        clock.instant += 2.hours
        assertEquals(Either.Right(joe), verifier.read(Jwt.sign(joe, key)))
        assertEquals(20_000L, currentTime)
        clock.instant += 2.minutes
        assertEquals(Either.Left(JwtProblem.UnknownKey("k2")), verifier.read(Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "k2"))))
        assertEquals(30_000L, currentTime)
    }
}
