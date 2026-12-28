package http.jwt

import arrow.core.Tuple7
import http.*
import http.Method.GET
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
 * [refresh] to require a successful refresh at that point.
 *
 * After a failed read, tokens cannot start another read for [failureRetry] (one second by default).
 * This is independent of [retry], the time to restore one of the [attempts]. If either limit prevents
 * checking an unfamiliar key and no cached key verifies the signature, verification reports
 * [io.github.nomisrev.jwt.JwtProblem.KeysUnavailable].
 * An explicit [Jwks.read] bypasses both limits.
 *
 * [conditional] enables HTTP revalidation on subsequent reads. Disable it for a browser issuer that does
 * not allow conditional request headers in CORS. Expose ETag, Date and Age for cross-origin revalidation.
 * The application caches parsed keys for this issuer separately from the transport's HTTP cache (RFC 9111, 6).
 * A response with no-cache still allows that key lifetime. A no-store result is used only by the caller.
 *
 * The answer is a 200 with a document of 256 kB at most, as `application/json` or `application/jwk-set+json` when it says
 * what it is: an endpoint of this library reads what it declares. No standard asks that of a JWKS document. One that is
 * served as something else is read with a request of one's own: `Jwks { … }` of [io.github.nomisrev.jwt.Jwks].
 */
@OptIn(GeneratedApi::class)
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
    conditional: Boolean = true,
    failureRetry: Duration = 1.seconds,
): Jwks {
    // Issuers serve it as `application/json`, and the registered name is `application/jwk-set+json` (RFC 7517, 8.5.1).
    val keySet = json or Format(MediaType("application/jwk-set+json"), Json)
    val document = ok(Parts.Pair(metadata, keySet<JsonObject>().limit(DOCUMENT_LIMIT)))
    // RFC 9110, 15.4.5. A 304 has no content, even when it carries Content-Length.
    val unchanged = case(Status.NotModified, metadata).transform({ it to null }, { it.first })
    val output = oneOf<Pair<Metadata, JsonObject?>>([document, unchanged]) { if (it.second == null) 1 else 0 }
    val fetch = Endpoint(GET, path, output) {
        Parts.Triple(Header.string("If-None-Match").optional(), Header.string("If-Modified-Since").optional(),
            Header.string("Cache-Control").optional())
    }.client(issuer)

    fun source(previous: Metadata?): Jwks.Source = Jwks.Source {
        val sent = clock.now()
        val validate = previous != null && conditional
        // RFC 9111, 4.3.1 and 5.2.1.4. Ask intermediaries to validate, including on an unfamiliar kid.
        val conditions = if (validate) Triple(previous.tag, previous.modified, "no-cache") else Triple(null, null, null)
        var response = fetch(conditions)
        if (response.second == null && !(validate && previous.matches(response.first))) {
            // A date-only 304 can omit Last-Modified. Without a match, get the full document once within the same timeout.
            check(conditions.first != null || conditions.second != null) { "Unsolicited JWKS 304." }
            response = fetch(Triple(null, null, "no-cache"))
            checkNotNull(response.second) { "Unsolicited JWKS 304." }
        }
        val [headers, replacement] = response
        val received = clock.now()
        val fields = headers.updated(if (replacement == null) previous else null, received)
        fields.update(replacement, sent, received, refresh, source(fields))
    }
    return Jwks.revalidating(
        rsa = rsa, refresh = refresh, retry = retry, attempts = attempts, timeout = timeout,
        clock = clock, maxAge = maxAge, failureRetry = failureRetry, source = source(null),
    )
}

private val metadata = Parts.Tuple7(
    Header.string("ETag").optional(), Header.string("Last-Modified").optional(),
    Header.string("Cache-Control").list(), Header.string("Expires").optional(),
    Header.string("Date").optional(), Header.string("Age").list(), Header.string("Vary").list(),
).transform(
    { Metadata(it.first, it.second, it.third, it.fourth, it.fifth, it.sixth, it.seventh) },
    { Tuple7(it.tag, it.modified, it.control, it.expires, it.date, it.age, it.vary) },
)
