package http.jwt

import http.*
import http.cache.*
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
    val document = keySet<JsonObject>().limit(DOCUMENT_LIMIT)
    val get = Endpoint(Method.GET, path, conditional(document, clock)) { conditions(clock) }.client(issuer)
    // An explicit key refresh must reach the transport even when the caller installed cache().
    suspend fun fetch(request: Conditions) = withoutCache { get(request) }

    fun source(previous: CacheMetadata?): Jwks.Source = Jwks.Source {
        val prior = if (conditional) previous else null
        var sent = clock.now()
        var result = fetch(if (prior == null) Conditions() else Conditions.revalidate(prior.validators))
        val merged = if (result is Conditional.NotModified) prior?.refreshedBy(result.metadata) else null
        if (result is Conditional.NotModified && merged == null) {
            // Retry once only when a conditional request actually went out (RFC 9111, 4.3.4).
            check(prior != null && prior.validators != Validators()) { "Unsolicited 304." }
            sent = clock.now()
            result = fetch(Conditions(control = CacheControl.NoCache))
        }
        val received = clock.now()
        val fields = when (result) {
            is Conditional.Found -> result.metadata
            is Conditional.NotModified -> checkNotNull(merged) { "Unsolicited 304." }
            Conditional.PreconditionFailed -> throw UnexpectedStatus(Status.PreconditionFailed)
        }
        val lifetime = fields.freshness(received) ?: refresh
        // RFC 9111, 5.2.2.2 and 6. Parsed keys have an application lifetime on no-cache.
        // Mandatory validation also closes the fallback path at expiry.
        val strict = fields.control.mustRevalidate
        val single = fields.singleUse || (strict && lifetime == Duration.ZERO)
        Jwks.Update(
            (result as? Conditional.Found)?.value, next = source(if (single) null else fields),
            validatedAt = received - fields.age(sent, received),
            refreshAfter = if (lifetime > Duration.ZERO) lifetime else refresh,
            validFor = if (strict && lifetime > Duration.ZERO) lifetime else Duration.INFINITE,
            retain = !single,
        )
    }
    return Jwks.revalidating(
        rsa = rsa, refresh = refresh, retry = retry, attempts = attempts, timeout = timeout,
        clock = clock, maxAge = maxAge, failureRetry = failureRetry, source = source(null),
    )
}
