package io.github.nomisrev.jwt

import arrow.core.raise.Raise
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
 * The document is read again after [refresh], and for a `kid` that it does not have (OpenID Connect Core, 10.1.1: "the
 * verifier knows to go back to the jwks_uri location to re-retrieve the keys when it sees an unfamiliar kid value"), but not
 * more often than every [retry]:
 * a key that the issuer rotated in is found, and a stream of tokens with made-up `kid`s is not a stream of requests.
 * Callers that need the document at the same time wait for one request, and its answer is theirs.
 * When the document cannot be read, the keys that are known stay in use, and it is asked for again after [retry].
 * While no document was ever read there are no keys to go on with: a token is refused with [JwtProblem.KeysUnavailable],
 * and the next token asks again, without waiting for [retry].
 *
 * A request for the document that takes longer than [timeout] has failed; `Duration.INFINITE` waits however long it takes.
 * While a request runs because the keys are old, a token signed by a key that they have is verified with them, without
 * waiting: only the caller that found the keys old waits for the request. A caller waits for it too when no document was ever read, or when its `kid` is not in the keys.
 *
 * An RSA key verifies its `alg`, and without one the algorithms of [rsa].
 */
class Jwks internal constructor(
    private val document: suspend () -> JsonObject,
    private val rsa: Set<Algorithm>,
    private val refresh: Duration,
    private val retry: Duration,
    private val timeout: Duration,
    private val clock: Clock,
) : KeySource() {
    /** [asked] is when the document was last asked for, [read] when it last arrived, and [failure] why it did not the last time. */
    private class State(val keys: List<Key>, val asked: Instant?, val read: Instant?, val failure: String?) {
        fun knows(kid: String?): Boolean = if (kid == null) keys.isNotEmpty() else keys.any { it.kid == kid }
    }

    private val mutex = Mutex()

    @Volatile
    private var state = State(emptyList(), null, null, null)

    private fun State.isStale(kid: String?): Boolean {
        // Without keys nothing is verified, so a read that failed is not waited out: the next caller asks again.
        if (read == null) return true
        val now = clock.now()
        if (asked != null && now - asked <= retry) return false
        return now - read > refresh || !knows(kid)
    }

    private suspend fun State.again(): State {
        val now = clock.now()
        return try {
            val read = if (timeout.isInfinite()) document()
            else withTimeoutOrNull(timeout) { document() } ?: return State(keys, now, read, "The document did not arrive within $timeout.")
            State(Key.jwks(read, rsa), now, now, null)
        } catch (e: CancellationException) {
            // The cancellation of this caller ends the read. One that the request threw by itself, as a timeout of its own
            // does, is a read that failed: it is not the caller that was cancelled.
            currentCoroutineContext().ensureActive()
            State(keys, now, read, e.message ?: e.toString())
        } catch (e: Error) {
            throw e
        } catch (e: Throwable) {
            // In a browser a request that fails can be a `JsException`, which is no `Exception`.
            State(keys, now, read, e.message ?: e.toString())
        }
    }

    context(raise: Raise<JwtProblem>)
    override suspend fun find(kid: String?): List<Key> {
        var current = state
        if (current.isStale(kid)) {
            current = if (current.read != null && current.knows(kid)) {
                // The keys are only old, and they have this one: the caller that asks first reads them again, and the others do not wait.
                if (!mutex.tryLock()) current
                else try {
                    if (state.isStale(kid)) state = state.again()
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
        if (current.read == null) raise.raise(JwtProblem.KeysUnavailable(current.failure.orEmpty()))
        return current.keys.filter { it.signs(kid) }
    }
}

/** With a client of your own, or with keys from somewhere else: [fetch] answers the document as text. `Jwks { keysOfTheDatabase() }`. */
fun Jwks(
    rsa: Set<Algorithm> = setOf(Algorithm.RS256),
    refresh: Duration = 1.hours,
    retry: Duration = 1.minutes,
    timeout: Duration = 10.seconds,
    clock: Clock = Clock.System,
    fetch: suspend () -> String,
): Jwks = Jwks({ parser.parseToJsonElement(fetch()).jsonObject }, rsa, refresh, retry, timeout, clock)
