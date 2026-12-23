package http

import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

// What a server tells a browser to do with its pages, in headers of the response. Spring Security writes them by default, and
// helmet is the middleware of Express for them: the defaults here are the ones the two agree on.

/** Which pages may show a response in a frame: what `X-Frame-Options` and `frame-ancestors` say. */
enum class Frames(internal val option: String?, internal val ancestors: String?) {
    /** No page: a response is never in a frame, so no page can put its own over it and take a click (clickjacking). */
    None("DENY", "'none'"),

    /** The pages of the same origin. */
    SameOrigin("SAMEORIGIN", "'self'"),

    /** Any page: nothing is said. */
    Any(null, null),
}

/**
 * Tells a browser how to treat the responses of these routes: `routes(…).with(securityHeaders())`.
 *
 * - `Strict-Transport-Security: max-age=…; includeSubDomains` (RFC 6797, 6.1): for [hsts], the browser asks this host, and with
 *   [subDomains] every host under it, over TLS only, whatever a link says. It is what closes the page of `http://host` that
 *   [crossOriginProtection] cannot tell from the server's own. It is written to a request that came over TLS only (7.2): behind a
 *   proxy that ends TLS a server sees `http`, and [tlsBefore] says that every request came over it. `null` writes none.
 * - `X-Content-Type-Options: nosniff` (Fetch, "X-Content-Type-Options header"): a response is what its `Content-Type` says, and a
 *   browser does not read an upload of a user as a script.
 * - `X-Frame-Options` (RFC 7034, 2.1) and `Content-Security-Policy: frame-ancestors` (CSP 3, 6.4.2), of [frames]: the first for
 *   browsers that do not know the second.
 * - [contentSecurityPolicy] is written as it is, in the place of the policy of [frames]: a policy of one's own says `frame-ancestors` itself.
 *
 * A header that a response has already is left as the handler wrote it. As with [cors], a response that the engine makes itself
 * has none of them.
 */
fun securityHeaders(
    hsts: Duration? = 365.days,
    subDomains: Boolean = true,
    tlsBefore: Boolean = false,
    frames: Frames = Frames.None,
    contentSecurityPolicy: String? = null,
): Middleware {
    require(hsts == null || (hsts.isFinite() && !hsts.isNegative())) { "A max age is finite and not negative, and this is $hsts." }
    require(contentSecurityPolicy == null || contentSecurityPolicy.all { it in ' '..'~' }) { "A policy is visible ASCII in one line (RFC 9110, 5.5)." }
    val transport = hsts?.let { "max-age=${it.inWholeSeconds}" + if (subDomains) "; includeSubDomains" else "" }
    val policy = contentSecurityPolicy ?: frames.ancestors?.let { "frame-ancestors $it" }
    return { next ->
        { request ->
            val response = next(request)
            val had = response.headers
            val added = Headers.Builder().apply {
                if (transport != null && (tlsBefore || request.origin?.secure == true) && HeaderName.StrictTransportSecurity !in had) add(HeaderName.StrictTransportSecurity, transport)
                if (HeaderName.XContentTypeOptions !in had) add(HeaderName.XContentTypeOptions, "nosniff")
                if (frames.option != null && HeaderName.XFrameOptions !in had) add(HeaderName.XFrameOptions, frames.option)
                if (policy != null && HeaderName.ContentSecurityPolicy !in had) add(HeaderName.ContentSecurityPolicy, policy)
            }.build()
            response.copy(headers = had + added)
        }
    }
}
