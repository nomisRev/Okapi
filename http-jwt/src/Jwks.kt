package http.jwt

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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

// The most that is read of a JWKS document. The largest of four that large issuers publish has 14 kB.
private const val DOCUMENT_LIMIT = 256L * 1024

/**
 * The keys of an issuer, read with the client of this library: the document is what [issuer] answers to a GET of [path].
 * `Jwks(google, "oauth2/v3/certs")`, where `google` is the HTTP client for the host of the issuer.
 * By default the first token after five minutes prompts a refresh. If the issuer cannot be reached,
 * known keys remain usable until fifteen minutes from the last successful read. Set [maxAge] equal to
 * [refresh] to require a successful refresh at that point. See [io.github.nomisrev.jwt.Jwks].
 *
 * The answer is a 200 with a document of 256 kB at most, as `application/json` or `application/jwk-set+json` when it says
 * what it is: an endpoint of this library reads what it declares. No standard asks that of a JWKS document. One that is
 * served as something else is read with a request of one's own: `Jwks { … }` of [io.github.nomisrev.jwt.Jwks].
 */
fun Jwks(
    issuer: HttpClient,
    path: String = ".well-known/jwks.json",
    rsa: Algorithm = Algorithm.RS256,
    refresh: Duration = 5.minutes,
    retry: Duration = 1.minutes,
    attempts: Int = 10,
    timeout: Duration = 10.seconds,
    clock: Clock = Clock.System,
    maxAge: Duration = 15.minutes,
): Jwks {
    // Issuers serve it as `application/json`, and the registered name is `application/jwk-set+json` (RFC 7517, 8.5.1).
    val keySet = json or Format(MediaType("application/jwk-set+json"), Json)
    val fetch: suspend () -> JsonObject = Endpoint(GET, path, ok(keySet<JsonObject>().limit(DOCUMENT_LIMIT))).client(issuer)
    // The client has read the document as JSON, with its limit. `Jwks` takes it as text, and reads it once more.
    return Jwks(rsa, refresh, retry, attempts, timeout, clock, maxAge) { fetch().toString() }
}
