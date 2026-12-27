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
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The keys of an issuer, as the JWKS document that it publishes has them.
 *
 * The document is read by the first token that needs it, or before that with [read]: `Jwks(issuer).also { it.read() }` has
 * the keys before a server takes its first request. It is read again at [refresh], and for a `kid` that it does
 * not have (OpenID Connect Core, 10.1.1: "the verifier knows to go back to the jwks_uri location to re-retrieve the keys
 * when it sees an unfamiliar kid value"): a key that the issuer rotated in is found at once.
 *
 * The reads are limited as the bucket of Auth0's `JwkProvider` limits them: [attempts] reads can follow each other, and
 * one more is allowed every [retry]. So a read that failed is tried again by the next token, and an issuer that is down,
 * or a stream of tokens with made-up `kid`s, costs one request every [retry] once the [attempts] are spent.
 *
 * The age of the keys counts from the last successful read. At [refresh] (five minutes by default) one caller asks
 * for the document again. While it waits, or if the read fails or the bucket is empty, the known keys stay in use
 * until [maxAge] (fifteen minutes by default). A successful read replaces all the keys at once.
 * Set [maxAge] equal to [refresh] to stop using the keys as soon as a read is due, or to `Duration.INFINITE`
 * to keep using them until a read succeeds.
 *
 * Callers with no document, an expired document or an unfamiliar `kid` wait for the same read. A request that takes
 * longer than [timeout] has failed. `Duration.INFINITE` waits however long it takes. A token is refused with
 * [JwtProblem.KeysUnavailable] while there is no unexpired document, or when its `kid` is missing and the last read failed.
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
    private val maxAge: Duration,
) : KeySource() {
    init {
        requireRsa(rsa)
        require(refresh >= Duration.ZERO) { "The refresh interval must be non-negative." }
        require(maxAge > Duration.ZERO && maxAge >= refresh) { "maxAge must be positive and at least refresh." }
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
    private var state = State([], null, null, attempts, null)

    /** The reads that the bucket has at [now]: one comes back every [retry], and it holds no more than [attempts]. */
    private fun State.reads(now: Instant): Int {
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

    /** Only a successful read starts the age of the document over. */
    private suspend fun State.asked(left: Int, since: Instant?): State = try {
        val arrived = if (timeout.isInfinite()) document() else withTimeoutOrNull(timeout) { document() }
        if (arrived == null) State(keys, read, "The document did not arrive within $timeout.", left, since)
        else State(Key.jwks(arrived, rsa), clock.now(), null, left, since)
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
     * not wait for the issuer. An application can also call this in its own coroutine before [refresh].
     *
     * Each call is a request to the issuer, whatever the age of the keys, and no longer than `timeout`. It is not counted
     * against `attempts`: those are for the reads that a token asks for, and it is the application that asks here.
     * A request that is under way when this is called answers this call too.
     *
     * It raises why the document could not be read. The keys that were known stay in use until [maxAge].
     */
    context(raise: Raise<JwtProblem.KeysUnavailable>)
    suspend fun read() {
        val current = state
        val answer = mutex.withLock {
            if (state === current) state = current.asked(current.left, current.since)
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
        val current = state
        val now = clock.now()
        if (current.read != null && current.knows(kid) && now - current.read < maxAge) {
            // Only the first caller waits for a refresh while the keys are still usable.
            if (now - current.read < refresh || current.reads(now) == 0 || !mutex.tryLock())
                return current.keys.filter { it.signs(kid) }
        } else {
            // Even an empty bucket can share a read already under way, including an application's read().
            mutex.lock()
        }
        val answer = try {
            if (state === current) state = current.again()
            state
        } finally {
            mutex.unlock()
        }
        // A slow read may have failed after the previous document expired.
        val failure = answer.failure
        if (answer.read == null || clock.now() - answer.read >= maxAge)
            raise.raise(JwtProblem.KeysUnavailable(failure ?: "The JWKS document has expired."))
        if (failure != null && !answer.knows(kid)) raise.raise(JwtProblem.KeysUnavailable(failure))
        return answer.keys.filter { it.signs(kid) }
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
    fetch: suspend () -> String,
): Jwks = Jwks({ parser.parseToJsonElement(fetch()).jsonObject }, rsa, refresh, retry, attempts, timeout, clock, maxAge)
