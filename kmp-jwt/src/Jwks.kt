package io.github.nomisrev.jwt

import arrow.core.raise.Raise
import arrow.core.raise.recover
import kotlinx.coroutines.CancellationException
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
 * The document is read again after [refresh], and for a `kid` that it does not have, but not more often than every [retry]:
 * a key that the issuer rotated in is found, and a stream of tokens with made-up `kid`s is not a stream of requests.
 * Callers that need the document at the same time wait for one request.
 * The document is read once before a `Jwks` is handed out, by [Jwks] and by [JwksOrThrow]: it has keys from its first moment.
 * When the document cannot be read again later, the keys that are known stay in use, and it is asked for again after [retry].
 *
 * A request for the document that takes longer than [timeout] has failed; `Duration.INFINITE` waits however long it takes.
 * While a request runs because the keys are old, a token signed by a key that they have is verified with them, without
 * waiting: only the caller that found the keys old waits for the request. A caller waits for it too when its `kid` is not in the keys.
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
        val now = clock.now()
        if (asked != null && now - asked <= retry) return false
        return read == null || now - read > refresh || !knows(kid)
    }

    private suspend fun State.again(): State {
        val now = clock.now()
        return try {
            val read = if (timeout.isInfinite()) document()
            else withTimeoutOrNull(timeout) { document() } ?: return State(keys, now, read, "The document did not arrive within $timeout.")
            State(Key.jwks(read, rsa), now, now, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            State(keys, now, read, e.message ?: e.toString())
        }
    }

    /** The first read, before the keys are handed out. It raises why the document could not be read. */
    context(raise: Raise<JwtProblem.KeysUnavailable>)
    internal suspend fun first(): Jwks {
        val first = mutex.withLock { state.again().also { state = it } }
        if (first.read == null) raise.raise(JwtProblem.KeysUnavailable(first.failure.orEmpty()))
        return this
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
                // Another caller may have read the document while this one waited.
                if (state.isStale(kid)) state = state.again()
                state
            }
        }
        // Not reached through `Jwks { }` and `JwksOrThrow { }`, which read first. It is here for a `Jwks` that starts without
        // keys, which issue 26 leaves open.
        if (current.read == null) raise.raise(JwtProblem.KeysUnavailable(current.failure.orEmpty()))
        return current.keys.filter { it.signs(kid) }
    }
}

/**
 * The keys of an issuer, with a client of your own or from somewhere else: [fetch] answers the document as text.
 * `Jwks { keysOfTheDatabase() }`.
 *
 * It reads the document before it returns, and waits for it no longer than [timeout]: a server that makes its `Jwks` before it
 * listens has the keys for its first request. A first read that fails raises why, and no `Jwks` is handed out.
 * To read the keys while the rest of an application starts, call it in `async`.
 */
context(_: Raise<JwtProblem.KeysUnavailable>)
suspend fun Jwks(
    rsa: Set<Algorithm> = setOf(Algorithm.RS256),
    refresh: Duration = 1.hours,
    retry: Duration = 1.minutes,
    timeout: Duration = 10.seconds,
    clock: Clock = Clock.System,
    fetch: suspend () -> String,
): Jwks = Jwks({ parser.parseToJsonElement(fetch()).jsonObject }, rsa, refresh, retry, timeout, clock).first()

/**
 * [Jwks] for where a first read that fails ends the program anyway, such as the start of a server:
 * it throws an [IllegalStateException] that says why.
 */
suspend fun JwksOrThrow(
    rsa: Set<Algorithm> = setOf(Algorithm.RS256),
    refresh: Duration = 1.hours,
    retry: Duration = 1.minutes,
    timeout: Duration = 10.seconds,
    clock: Clock = Clock.System,
    fetch: suspend () -> String,
): Jwks = recover({ Jwks(rsa, refresh, retry, timeout, clock, fetch) }) { throw IllegalStateException("The keys cannot be read: ${it.reason}") }
