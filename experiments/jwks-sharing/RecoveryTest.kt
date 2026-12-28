package io.github.nomisrev.jwt

import arrow.core.Either
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A single-threaded model. The only interleaving points are the suspended callback and acknowledgement. */
private class RestartableSlot : Slot {
    var current = Snapshot(Version(1L, 0L), null)
        private set
    private var ticket = 0L
    var rejectBeforeCommit = false
    var acknowledge: suspend (Version) -> RefreshResult = { RefreshResult.Committed(it) }
    var onLost: (Snapshot) -> RefreshResult = { RefreshResult.Unconfirmed }

    fun expire() { ticket++ }

    fun restart() {
        expire()
        val version = current.version
        current = Snapshot(Version(version.generation + 1, version.revision), current.value)
    }

    override suspend fun snapshot() = current

    override suspend fun refresh(observed: Version, mode: Mode, load: suspend () -> String): RefreshResult {
        if (observed != current.version || mode == Mode.JoinOnly) return RefreshResult.Current(current)
        val mine = ++ticket
        val body = load()
        if (mine != ticket || current.version != observed) return onLost(current)
        if (rejectBeforeCommit) return RefreshResult.Unconfirmed
        current = Snapshot(observed.next(), body)
        return acknowledge(current.version)
    }
}

class RecoveryTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
    private val joe = Joe("joe", 9999999999, true)
    private val slot = RestartableSlot()
    private val binding = JwksCache { slot }.forIssuer("issuer")
    private fun keys(attempts: Int = 1, read: suspend () -> Jwks.Update) = Jwks.revalidating(
        clock = clock, attempts = attempts, sharing = Jwks.Sharing(binding, "test") { error("no validator") },
    ) { read() }

    @Test
    fun `a delayed owner cannot use its unpublished answer at the winning revision`() = runTest {
        val a = SigningKey.generate(Algorithm.ES256, kid = "first")
        val b = SigningKey.generate(Algorithm.ES256, kid = "second")
        val old = Jwt.sign(joe, a)
        val winner = Jwt.sign(joe, b)
        // Reproduce a backend returning the winner to a caller whose own load ran.
        slot.onLost = { RefreshResult.Current(it) }
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val slow = keys { entered.complete(Unit); resume.await(); Jwks.Update(jwkSet(a)) }
        val late = async { Jwt.verifier<Joe>(slow, clock = clock).read(old) }
        entered.await()
        slot.expire()
        val peer = Jwt.verifier<Joe>(keys { Jwks.Update(jwkSet(b)) }, clock = clock)
        assertEquals(Either.Right(joe), peer.read(winner))
        resume.complete(Unit)
        assertIs<JwtProblem.KeysUnavailable>(late.await().leftOrNull())
        assertEquals(Either.Right(joe), peer.read(winner))
        assertIs<JwtProblem.KeysUnavailable>(peer.read(old).leftOrNull())
        assertEquals(1L, slot.current.version.revision)
    }

    @Test
    fun `uncertain publication discards the private result and the next lookup observes the actual record`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, key)
        var calls = 0
        fun fresh() = Jwt.verifier<Joe>(keys { calls++; Jwks.Update(jwkSet(key)) }, clock = clock)
        slot.rejectBeforeCommit = true
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(token).leftOrNull())
        assertEquals(1, calls)
        assertNull(slot.current.value)
        slot.rejectBeforeCommit = false
        slot.acknowledge = { error("acknowledgement lost after commit") }
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(token).leftOrNull())
        assertEquals(2, calls)
        assertEquals(1L, slot.current.version.revision)
        assertEquals(Either.Right(joe), fresh().read(token))
        assertEquals(2, calls)
    }

    @Test
    fun `ownership can expire without a change of revision`() = runTest {
        val source = keys {
            slot.expire()
            Jwks.Update(jwkSet())
        }
        assertFailsWith<IllegalStateException> { source.readOrThrow() }
        assertNull(slot.current.value)
        assertEquals(0L, slot.current.version.revision)
        keys { Jwks.Update(jwkSet()) }.readOrThrow()
        assertEquals(1L, slot.current.version.revision)
    }

    @Test
    fun `cancelling while awaiting acknowledgement cannot undo a published record`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        val published = CompletableDeferred<Unit>()
        slot.acknowledge = { published.complete(Unit); awaitCancellation() }
        var calls = 0
        fun fresh() = Jwt.verifier<Joe>(keys { calls++; Jwks.Update(jwkSet(key)) }, clock = clock)
        val owner = async { fresh().read(token) }
        published.await()
        owner.cancelAndJoin()
        assertTrue(owner.isCancelled)
        slot.restart()
        assertEquals(Either.Right(joe), fresh().read(token))
        assertEquals(1, calls)
    }

    @Test
    fun `a restart fences old owners and rejects an observation from the previous generation`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, key)
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val slow = keys { entered.complete(Unit); resume.await(); Jwks.Update(jwkSet(key)) }
        val late = async { Jwt.verifier<Joe>(slow, clock = clock).read(token) }
        entered.await()
        val old = slot.current
        slot.restart()
        resume.complete(Unit)
        assertIs<JwtProblem.KeysUnavailable>(late.await().leftOrNull())
        assertNull(slot.current.value)
        assertEquals(old.version.revision, slot.current.version.revision)
        val stale = object : Slot by slot { override suspend fun snapshot() = old }
        val cache = JwksCache { stale }.forIssuer("issuer")
        val source = Jwks.revalidating(clock = clock, sharing = Jwks.Sharing(cache, "test") { error("unused") }) {
            Jwks.Update(jwkSet(key))
        }
        assertFailsWith<IllegalStateException> { source.readOrThrow() }
        assertNull(slot.current.value)
        keys { Jwks.Update(jwkSet(key)) }.readOrThrow()
        assertEquals(Version(2L, 1L), slot.current.version)
    }

    @Test
    fun `reopening a retained record preserves age and the spent budget`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "a")
        val token = Jwt.sign(joe, key)
        val missing = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "b"))
        var calls = 0
        fun fresh() = Jwt.verifier<Joe>(keys {
            if (++calls > 1) error("issuer offline")
            Jwks.Update(jwkSet(key), validatedAt = clock.now() - 840.seconds)
        }, clock = clock)
        assertEquals(Either.Right(joe), fresh().read(token))
        clock.instant += 59.seconds
        slot.restart()
        assertEquals(Either.Right(joe), fresh().read(token))
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(missing).leftOrNull())
        assertEquals(1, calls)
        clock.instant += 1.seconds
        assertIs<JwtProblem.KeysUnavailable>(fresh().read(token).leftOrNull())
        assertEquals(2, calls)
    }
}
