package http

import http.HeaderName.SecFetchSite
import kotlinx.io.bytestring.encodeToByteString

// Protection against cross-site request forgery without a token: a browser says where a request comes from, and a request of
// another site that is not safe is refused. It is Go's `net/http.CrossOriginProtection` (Go 1.25, src/net/http/csrf.go),
// rule for rule. Why it is not part of cors, and what Spring Security and others do: tools/review/design/39-cross-origin-protection.md.

/**
 * Refuses, with 403, a request that a page of another origin makes a browser send, and that is not safe:
 * `routes(…).with(cors(origins = [app]), crossOriginProtection(trusted = [app]))`. Such a request is a form's `POST` of another
 * site, which a browser sends without a preflight and with the user's cookies, so the handler would run for that site. [cors]
 * does not stop it: it decides only what the page may read of the answer.
 *
 * So the two are configured apart, as Go and Django keep them: an origin whose pages may write through [cors] is in [trusted]
 * as well, or its `PUT` passes the preflight and is then refused here. [cors] goes outside, so that a refusal carries its
 * headers and the page can read why.
 *
 * In this order (Go's `CrossOriginProtection.Check`):
 * 1. A safe method, `GET`, `HEAD`, `OPTIONS`, `TRACE` (RFC 9110, 9.2.1) or `QUERY` (RFC 10008, 2), goes to the routes. So a
 *    safe request must change nothing, as RFC 9110 asks of it anyway. Go lets in `GET`, `HEAD` and `OPTIONS`.
 * 2. `Sec-Fetch-Site: same-origin` or `none` goes to the routes: the browser says that the page is of this origin, or that the
 *    user made the request (Fetch Metadata, 2.3). Any other value is refused, as in Go and Rails, though Fetch Metadata says to
 *    ignore a value that it does not define (a departure, in docs/standards.md). Browsers have sent it since 2023, but only to
 *    a URL that is potentially trustworthy (Fetch Metadata, 3): `https`, and `localhost` or a loopback address.
 * 3. Without `Sec-Fetch-Site`, a request without `Origin` goes to the routes: it is of an older browser on the same origin,
 *    or of no browser. One whose `Origin` has the host and port of [Request.origin], which is what `Host` says, goes to the
 *    routes as well, whatever the two schemes: behind a proxy that ends TLS the server sees `http`. Any other is refused.
 *    That this lets in a page of `http://host` on `https://host` is Go's choice too; HSTS (RFC 6797) closes it. On plain `http`
 *    of another host this is the rule for every browser, and a form of the server's own page under
 *    `Referrer-Policy: no-referrer` says `Origin: null` (Fetch, 3.2), which is refused, as in Go.
 *
 * A request that would be refused goes to the routes when its `Origin` is one of [trusted], or when it is a request of an
 * operation of [exempt], by its method and its path, captures included: `exempt = [callback]`, the endpoint of a route
 * (`route.operation` gives it), for a callback that an identity provider's page posts to (OAuth 2's
 * `form_post`, SAML), which may say `Origin: null`. A trusted origin may make the browser send any request; whether its pages
 * may read the answers is [cors]'s to say.
 *
 * An empty `Sec-Fetch-Site` or `Origin` is as none, as Go reads them. The answer to a refused request is a 403 that says why,
 * with `X-Content-Type-Options: nosniff`, as Go's `http.Error`. It reaches no route.
 *
 * An endpoint that is secured with a cookie applies the same rules by itself, without this: see [Security.apiKey]. This is for
 * what else a browser sends by itself (`Basic`, a client certificate, an address that only the user's network reaches), and for
 * the routes that read a cookie as a part.
 */
fun crossOriginProtection(trusted: Set<Origin> = [], exempt: Set<Operation> = []): Middleware = { next ->
    { request -> if (crossSite(request) && !excused(request, trusted, exempt)) refused(request) else next(request) }
}

/** Whether [request] is not safe, and a browser said that it comes from a page of another origin. */
internal fun crossSite(request: Request): Boolean {
    if (request.method.safe) return false
    when (request.headers[SecFetchSite]?.takeIf { it.isNotEmpty() }) {
        null -> {}
        "same-origin", "none" -> return false
        else -> return true
    }
    val origin = request.headers[HeaderName.Origin]?.takeIf { it.isNotEmpty() } ?: return false
    val own = request.origin ?: return true
    return originOrNull(origin)?.authority != own.authority
}

private fun excused(request: Request, trusted: Set<Origin>, exempt: Set<Operation>): Boolean =
    exempt.any { it.answers(request) } || trusted(request, trusted)

internal fun trusted(request: Request, trusted: Set<Origin>): Boolean =
    request.headers[HeaderName.Origin]?.let(::originOrNull)?.let { it in trusted } == true

internal fun refused(request: Request): Response {
    val why = if (!request.headers[SecFetchSite].isNullOrEmpty()) {
        "A cross-origin request, as Sec-Fetch-Site says."
    } else {
        "A cross-origin request, or a browser that is out of date: there is no Sec-Fetch-Site, and Origin is not the host of the server."
    }
    return Response(
        Status.Forbidden,
        [HeaderName.ContentType to "text/plain; charset=utf-8", HeaderName.XContentTypeOptions to "nosniff"],
        Content.Bytes(why.encodeToByteString()),
    )
}
