package io.github.nomisrev.jwt

import arrow.core.raise.Raise
import arrow.core.raise.recover
import kotlinx.coroutines.CancellationException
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
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The keys of an issuer, as the JWKS document that it publishes has them.
 *
 * The document is read by the first token that needs it, or before that with [read]: `Jwks(issuer).also { it.read() }` has
 * the keys before a server takes its first request. It is read again after [refresh], and for a `kid` that it does
 * not have (OpenID Connect Core, 10.1.1: "the verifier knows to go back to the jwks_uri location to re-retrieve the keys
 * when it sees an unfamiliar kid value"): a key that the issuer rotated in is found at once.
 *
 * The reads are limited as the bucket of Auth0's `JwkProvider` limits them: [attempts] reads can follow each other, and
 * one more is allowed every [retry]. So a read that failed is tried again by the next token, and an issuer that is down,
 * or a stream of tokens with made-up `kid`s, costs one request every [retry] once the [attempts] are spent.
 *
 * Callers that need the document at the same time wait for one request, and its answer is theirs.
 * When the document cannot be read, the keys that are known stay in use. A token is refused with
 * [JwtProblem.KeysUnavailable] while no document was ever read, and when its `kid` is not in the keys and the last read
 * failed: neither says anything about the token.
 *
 * A request for the document that takes longer than [timeout] has failed; `Duration.INFINITE` waits however long it takes.
 * While a request runs because the keys are old, a token signed by a key that they have is verified with them, without
 * waiting: only the caller that found the keys old waits for the request. A caller waits for it too when no document was
 * ever read, or when its `kid` is not in the keys.
 *
 * An RSA key verifies its `alg`, and without one [rsa].
 */
class Jwks internal constructor(
    private val document: suspend () -> JsonObject,
    private val rsa: Algorithm,
    private val refresh: Duration,
    private val retry: Duration,
    private val attempts: Int,
    private val timeout: Duration,
    private val clock: Clock,
) : KeySource() {
    init {
        requireRsa(rsa)
        require(attempts > 0) { "With $attempts attempts the document is never read: one or more." }
    }

    /**
     * [read] is when the document last arrived, and [failure] why it did not the last time that it was asked for.
     * The bucket had [left] reads at [since], and the time for the next one counts from there.
     */
    private class State(val keys: List<Key>, val read: Instant?, val failure: String?, val left: Int, val since: Instant?) {
        /** A `kid` can be new only to keys that have one: where no key has, it is no reason to read the document again. */
        fun knows(kid: String?): Boolean = if (kid == null || keys.none { it.kid != null }) keys.isNotEmpty() else keys.any { it.kid == kid }
    }

    private val mutex = Mutex()

    @Volatile
    private var state = State(emptyList(), null, null, attempts, null)

    /** The reads that the bucket has at [now]: one comes back every [retry], and it holds no more than [attempts]. */
    private fun State.reads(now: Instant): Int {
        val since = since ?: return attempts
        val back = if (retry > Duration.ZERO) (now - since) / retry else Double.POSITIVE_INFINITY
        return if (back >= attempts - left) attempts else left + back.toInt().coerceAtLeast(0)
    }

    /** Whether the document is wanted for a token with this [kid], and the bucket has a read for it. */
    private fun State.isDue(kid: String?): Boolean {
        val now = clock.now()
        return (read == null || now - read > refresh || !knows(kid)) && reads(now) > 0
    }

    /** This state after a read that a token asked for: it takes one from the bucket. */
    private suspend fun State.again(): State {
        val now = clock.now()
        val had = reads(now).coerceAtLeast(1)
        // The time that brought reads back is spent, and what is over of it counts for the next one.
        val from = if (since == null || had == attempts) now else since + retry * (had - left)
        return asked(now, had - 1, from)
    }

    /** This state after a request for the document at [now], with a bucket that has [left] reads since [since]. */
    private suspend fun State.asked(now: Instant, left: Int, since: Instant?): State = try {
        val arrived = if (timeout.isInfinite()) document() else withTimeoutOrNull(timeout) { document() }
        if (arrived == null) State(keys, read, "The document did not arrive within $timeout.", left, since)
        else State(Key.jwks(arrived, rsa), now, null, left, since)
    } catch (e: CancellationException) {
        // The cancellation of this caller ends the read. One that the request threw by itself, as a timeout of its own
        // does, is a read that failed: it is not the caller that was cancelled.
        currentCoroutineContext().ensureActive()
        State(keys, read, e.message ?: e.toString(), left, since)
    } catch (e: Error) {
        throw e
    } catch (e: Throwable) {
        // In a browser a request that fails can be a `JsException`, which is no `Exception`.
        State(keys, read, e.message ?: e.toString(), left, since)
    }

    /**
     * Reads the document now, and not when a token needs it. Before a server takes its first request, its first tokens do
     * not wait for the issuer. In a coroutine of the application, every half hour, no token ever does: the keys are not
     * old when one arrives.
     *
     * Each call is a request to the issuer, whatever the age of the keys, and no longer than `timeout`. It is not counted
     * against `attempts`: those are for the reads that a token asks for, and it is the application that asks here.
     * A request that is under way when this is called answers this call too.
     *
     * It raises why the document could not be read. The keys that were known stay in use then, and a token asks again as
     * it would have.
     */
    context(raise: Raise<JwtProblem.KeysUnavailable>)
    suspend fun read() {
        val current = state
        val answer = mutex.withLock {
            if (state === current) state = current.asked(clock.now(), current.left, current.since)
            state
        }
        answer.failure?.let { raise.raise(JwtProblem.KeysUnavailable(it)) }
    }

    /**
     * [read] for where keys that cannot be read end the program anyway, such as the start of a server:
     * it throws an [IllegalStateException] that says why.
     */
    suspend fun readOrThrow(): Unit = recover({ read() }) { throw IllegalStateException("The keys cannot be read: ${it.reason}") }

    context(raise: Raise<JwtProblem>)
    override suspend fun find(kid: String?): List<Key> {
        var current = state
        if (current.isDue(kid)) {
            current = if (current.read != null && current.knows(kid)) {
                // The keys are only old, and they have this one: the caller that asks first reads them again, and the others do not wait.
                if (!mutex.tryLock()) current
                else try {
                    if (state.isDue(kid)) state = state.again()
                    state
                } finally {
                    mutex.unlock()
                }
            } else mutex.withLock {
                // Another caller may have asked for the document while this one waited: its answer is this caller's too,
                // also when it is that the document cannot be read. So one request is under way at a time.
                if (state === current) state = current.again()
                state
            }
        }
        // Neither says anything about the token: there are no keys, or the keys could not be asked about its `kid`.
        val failure = current.failure
        if (current.read == null || (failure != null && !current.knows(kid))) raise.raise(JwtProblem.KeysUnavailable(failure.orEmpty()))
        return current.keys.filter { it.signs(kid) }
    }
}

/** With a client of your own, or with keys from somewhere else: [fetch] answers the document as text. `Jwks { keysOfTheDatabase() }`. */
fun Jwks(
    rsa: Algorithm = Algorithm.RS256,
    refresh: Duration = 1.hours,
    retry: Duration = 1.minutes,
    attempts: Int = 10,
    timeout: Duration = 10.seconds,
    clock: Clock = Clock.System,
    fetch: suspend () -> String,
): Jwks = Jwks({ parser.parseToJsonElement(fetch()).jsonObject }, rsa, refresh, retry, attempts, timeout, clock)
