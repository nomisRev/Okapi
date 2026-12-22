package http.jwt

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.Endpoint
import http.Format
import http.HttpClient
import http.MediaType
import http.Method.GET
import http.client
import http.json
import http.ok
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwks
import io.github.nomisrev.jwt.JwtProblem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// The most that is read of a JWKS document. The largest of four that large issuers publish has 14 kB.
private const val DOCUMENT_LIMIT = 256L * 1024

/**
 * The keys of an issuer, read with the client of this library: the document is what [issuer] answers to a GET of [path].
 * `Jwks(google, "oauth2/v3/certs")`, where `google` is the HTTP client for the host of the issuer.
 *
 * As [io.github.nomisrev.jwt.Jwks], whose parameters the others are, it reads the document before it returns, and a first
 * read that fails raises why. [JwksOrThrow] is for the start of a server.
 */
context(_: Raise<JwtProblem.KeysUnavailable>)
suspend fun Jwks(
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
    // The client has read the document as JSON, with its limit. `Jwks` takes it as text, and reads it once more.
    return Jwks(rsa, refresh, retry, timeout, clock) { fetch().toString() }
}

/**
 * [Jwks] for where a first read that fails ends the program anyway, such as the start of a server:
 * it throws an [IllegalStateException] that says why.
 */
suspend fun JwksOrThrow(
    issuer: HttpClient,
    path: String = ".well-known/jwks.json",
    rsa: Set<Algorithm> = setOf(Algorithm.RS256),
    refresh: Duration = 1.hours,
    retry: Duration = 1.minutes,
    timeout: Duration = 10.seconds,
    clock: Clock = Clock.System,
): Jwks = recover({ Jwks(issuer, path, rsa, refresh, retry, timeout, clock) }) { throw IllegalStateException("The keys cannot be read: ${it.reason}") }
