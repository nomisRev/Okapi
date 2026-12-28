package io.github.nomisrev.jwt

import arrow.core.raise.Raise
import arrow.core.raise.recover
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The keys of an issuer, as the JWKS document that it publishes has them.
 *
 * The document is read by the first token that needs it, or before that with [read]: `Jwks(issuer).also { it.read() }` has
 * the keys before a server takes its first request. A token can trigger another read at [refresh] or for
 * an unfamiliar `kid` (OpenID Connect Core, 10.1.1), subject to both limits below.
 *
 * The bucket allows [attempts] token reads in a burst and restores one read every [retry]. After a read fails,
 * tokens share that failure for [failureRetry] (one second by default), even if the bucket still has reads.
 * Set [failureRetry] to `Duration.ZERO` to let the next token try immediately.
 *
 * The age of the keys counts from the last successful read. At [refresh] (five minutes by default) one caller asks
 * for the document again. While it waits, or if the read fails or the bucket is empty, the known keys stay in use
 * until [maxAge] (fifteen minutes by default). A successful read replaces all the keys at once.
 * Set [maxAge] equal to [refresh] to stop using the keys as soon as a read is due, or to `Duration.INFINITE`
 * to keep using them until a read succeeds.
 *
 * Callers with no document, an expired document or an unfamiliar `kid` wait for the same read. A request that takes
 * longer than [timeout] has failed. `Duration.INFINITE` waits however long it takes. A token is refused with
 * [JwtProblem.KeysUnavailable] while there is no unexpired document, or when a required read failed or was
 * suppressed and no eligible cached key verifies the signature. A successful read can confirm
 * [JwtProblem.UnknownKey] even on the last attempt.
 *
 * An RSA key verifies its `alg`, and without one [rsa].
 */
class Jwks internal constructor(
    private val source: Source,
    private val rsa: Algorithm,
    private val refresh: Duration,
    private val retry: Duration,
    private val attempts: Int,
    private val timeout: Duration,
    private val clock: Clock,
    private val maxAge: Duration,
    private val failureRetry: Duration,
) : KeySource() {
    companion object {
        /** Read from a source that can revalidate keys without transmitting the document again. */
        fun revalidating(
            rsa: Algorithm = Algorithm.RS256,
            refresh: Duration = 5.minutes,
            retry: Duration = 1.minutes,
            attempts: Int = 10,
            timeout: Duration = 10.seconds,
            clock: Clock = Clock.System,
            maxAge: Duration = 15.minutes,
            failureRetry: Duration = 1.seconds,
            source: Source,
        ): Jwks = Jwks(source, rsa, refresh, retry, attempts, timeout, clock, maxAge, failureRetry)
    }

    /** A source that can confirm an earlier document. For a source of text use `Jwks { text() }`. */
    fun interface Source {
        suspend fun load(): Update
    }

    /**
     * A [replacement] document, or null when the previous document was successfully revalidated.
     * [next] may capture a validator for the next read. It takes effect only after the document is accepted.
     * If absent, the next request uses the original source again.
     * [validatedAt] defaults to the time of this read. Both durations count from that instant and can only
     * shorten the configured intervals. With [retain] false only the requesting caller gets the result.
     */
    class Update(
        val replacement: JsonObject?,
        val next: Source? = null,
        val validatedAt: Instant? = null,
        val refreshAfter: Duration = Duration.INFINITE,
        val validFor: Duration = Duration.INFINITE,
        val retain: Boolean = true,
    )

    init {
        requireRsa(rsa)
        require(refresh >= Duration.ZERO) { "The refresh interval must be non-negative." }
        require(failureRetry >= Duration.ZERO) { "The delay after a failed read must be non-negative." }
        require(maxAge > Duration.ZERO && maxAge >= refresh) { "maxAge must be positive and at least refresh." }
        require(attempts > 0) { "With $attempts attempts the document is never read: one or more." }
    }

    private class Document(
        val keys: List<Key>, val validatedAt: Instant, val refresh: Duration, val maxAge: Duration,
        val next: Source?, val retain: Boolean,
    ) {
        /** A `kid` can be new only to keys that have one: where no key has, it is no reason to read the document again. */
        fun knows(kid: String?): Boolean = if (kid == null || keys.none { it.kid != null }) keys.isNotEmpty() else keys.any { it.kid == kid }
        fun expired(now: Instant): Boolean = now - validatedAt >= maxAge
    }

    private class Failure(val reason: String, val at: Instant)
    private class State(val document: Document?, val failure: Failure?, val left: Int, val since: Instant?)

    private val mutex = Mutex()

    @Volatile
    private var state = State(null, null, attempts, null)

    /** A failure delays token reads without changing when the bucket refills. */
    private fun State.reads(now: Instant): Int {
        if (failure != null && failureRetry > Duration.ZERO && now - failure.at < failureRetry) return 0
        val since = since ?: return attempts
        val back = if (retry > Duration.ZERO) (now - since) / retry else Double.POSITIVE_INFINITY
        return if (back >= attempts - left) attempts else left + back.toInt().coerceAtLeast(0)
    }

    /** A token can ask for a new read only when there is one left in the bucket. */
    private suspend fun State.again(): State {
        val now = clock.now()
        val had = reads(now)
        if (had == 0) return this
        // The time that brought reads back is spent, and what is over of it counts for the next one.
        val from = when {
            since == null || had == attempts -> now
            had == left -> since
            else -> since + retry * (had - left)
        }
        return asked(had - 1, from)
    }

    /** Decode before publishing the validator. A failed or cancelled read cannot leave a new validator on old keys. */
    private suspend fun State.asked(left: Int, since: Instant?): State = try {
        val load = document?.next ?: source
        val update = if (timeout.isInfinite()) load.load() else withTimeoutOrNull(timeout) { load.load() }
        checkNotNull(update) { "The document did not arrive within $timeout." }
        val keys = update.replacement?.let { Key.jwks(it, rsa) }
            ?: checkNotNull(document) { "No JWKS document to revalidate." }.keys
        currentCoroutineContext().ensureActive()
        val now = clock.now()
        val accepted = Document(
            keys, minOf(update.validatedAt ?: now, now), minOf(refresh, update.refreshAfter),
            minOf(maxAge, update.validFor), update.next, update.retain,
        )
        check(!accepted.expired(now)) { "The received JWKS document has expired." }
        State(accepted, null, left, since)
    } catch (e: Error) {
        throw e
    } catch (e: Throwable) {
        // In a browser a request that fails can be a `JsException`, which is no `Exception`.
        // A request's own timeout counts as a failure. A cancelled caller leaves no failure or delay.
        currentCoroutineContext().ensureActive()
        State(document, Failure(e.message ?: e.toString(), clock.now()), left, since)
    }

    // Called with the mutex held. A one-use answer never goes into shared state, even for waiting callers.
    private suspend fun load(current: State, explicit: Boolean): State {
        val latest = state
        if (latest !== current && (latest.document != null || latest.failure != null)) return latest
        val answer = if (explicit) latest.asked(latest.left, latest.since) else latest.again()
        state = if (answer.document?.retain == false) State(null, null, answer.left, answer.since) else answer
        return answer
    }

    /**
     * Reads the document now, and not when a token needs it. Before a server takes its first request, its first tokens do
     * not wait for the issuer. An application can also call this in its own coroutine before [refresh].
     *
     * Each call requests the document regardless of its age or [failureRetry], within [timeout].
     * Only reads requested by tokens count against [attempts].
     * A request that is under way when this is called answers this call too.
     *
     * It raises why the document could not be read. The keys that were known stay in use until [maxAge].
     */
    context(raise: Raise<JwtProblem.KeysUnavailable>)
    suspend fun read() {
        val current = state
        val answer = mutex.withLock { load(current, explicit = true) }
        answer.failure?.let { raise.raise(JwtProblem.KeysUnavailable(it.reason)) }
    }

    /**
     * [read] for where keys that cannot be read end the program anyway, such as the start of a server:
     * it throws an [IllegalStateException] that says why.
     */
    suspend fun readOrThrow(): Unit = recover({ read() }) { throw IllegalStateException("The keys cannot be read: ${it.reason}") }

    context(raise: Raise<JwtProblem>)
    override suspend fun find(kid: String?): KeyCandidates {
        val current = state
        val now = clock.now()
        val cached = current.document
        if (cached != null && cached.knows(kid) && !cached.expired(now)) {
            // Only the first caller waits for a refresh while the keys are still usable.
            if (now - cached.validatedAt < cached.refresh || current.reads(now) == 0 || !mutex.tryLock())
                return KeyCandidates(cached.keys.filter { it.signs(kid) })
        } else {
            // Even an empty bucket can share a read already under way, including an application's read().
            mutex.lock()
        }
        val answer = try {
            load(current, explicit = false)
        } finally {
            mutex.unlock()
        }
        // A completed read supplies a new state. Waiters share the last attempt, but an unchanged state
        // or a discarded one-use answer cannot confirm that a key is missing.
        val document = answer.document
        val failure = when {
            answer.failure != null -> answer.failure.reason
            answer === current || document == null -> "No JWKS read attempts are available."
            else -> null
        }
        // A slow read may have failed after the previous document expired.
        if (document == null || document.expired(clock.now()))
            raise.raise(JwtProblem.KeysUnavailable(failure ?: "The JWKS document has expired."))
        val unavailable = if (failure != null && !document.knows(kid)) JwtProblem.KeysUnavailable(failure) else null
        return KeyCandidates(document.keys.filter { it.signs(kid) }, unavailable)
    }
}

/** With a client of your own, or with keys from somewhere else: [fetch] answers the document as text. `Jwks { keysOfTheDatabase() }`. */
fun Jwks(
    rsa: Algorithm = Algorithm.RS256,
    refresh: Duration = 5.minutes,
    retry: Duration = 1.minutes,
    attempts: Int = 10,
    timeout: Duration = 10.seconds,
    clock: Clock = Clock.System,
    maxAge: Duration = 15.minutes,
    failureRetry: Duration = 1.seconds,
    fetch: suspend () -> String,
): Jwks = Jwks.revalidating(rsa, refresh, retry, attempts, timeout, clock, maxAge, failureRetry) {
    Jwks.Update(parser.parseToJsonElement(fetch()).jsonObject)
}
