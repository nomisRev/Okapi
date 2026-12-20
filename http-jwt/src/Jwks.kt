package http.jwt

import arrow.core.raise.Raise
import http.Endpoint
import http.Format
import http.HttpClient
import http.MediaType
import http.Method.GET
import http.client
import http.json
import http.ok
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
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
 * When the document cannot be read, the keys that are known stay in use, and it is asked for again after [retry].
 * When no document was ever read, a token is refused with [JwtProblem.KeysUnavailable].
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

// The most that is read of a JWKS document. The largest of four that large issuers publish has 14 kB.
private const val DOCUMENT_LIMIT = 256L * 1024

/**
 * With the client of this library: the document is what [issuer] answers to a GET of [path].
 * `Jwks(google, "oauth2/v3/certs")`, where `google` is the HTTP client for the host of the issuer.
 */
fun Jwks(
    issuer: HttpClient,
    path: String = ".well-known/jwks.json",
    rsa: Set<Algorithm> = setOf(Algorithm.RS256),
    refresh: Duration = 1.hours,
    retry: Duration = 1.minutes,
    timeout: Duration = 10.seconds,
    clock: Clock = Clock.System,
): Jwks {
    // Issuers serve it as `application/json`, and the registered name is `application/jwk-set+json` (RFC 7517, 8.5.1).
    val keySet = json or Format(MediaType("application/jwk-set+json"), Json)
    val fetch: suspend () -> JsonObject = Endpoint(GET, path, ok(keySet<JsonObject>().limit(DOCUMENT_LIMIT))).client(issuer)
    return Jwks(fetch, rsa, refresh, retry, timeout, clock)
}
