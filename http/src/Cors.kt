package http

import http.HeaderName.AccessControlAllowCredentials
import http.HeaderName.AccessControlAllowHeaders
import http.HeaderName.AccessControlAllowMethods
import http.HeaderName.AccessControlAllowOrigin
import http.HeaderName.AccessControlExposeHeaders
import http.HeaderName.AccessControlMaxAge
import http.HeaderName.AccessControlRequestHeaders
import http.HeaderName.AccessControlRequestMethod
import http.HeaderName.Vary
import kotlin.time.Duration

// The CORS protocol of the Fetch standard (https://fetch.spec.whatwg.org/#http-cors-protocol), on the side of a server.
// How Ktor, http4k, Spring, Go's rs/cors, ASP.NET Core and tower-http do it, and why each choice here was made: issues/36-cors.md.

/**
 * Lets a page of one of [origins] read the responses of these routes, which a browser keeps from it without this:
 * `routes(…).with(cors(origins = [Origin("https://app.example.com")], methods = [PUT, DELETE], headers = [HeaderName.Authorization, HeaderName.ContentType]))`.
 *
 * It decides what a page may **read**, and not what a request may **do**: a browser sends a form's `POST` of another site without
 * asking, and the handler runs whether or not the page can read the answer. To refuse such a request, put [crossOriginProtection]
 * around the routes as well.
 *
 * It goes around [routes], and not inside [Route.around]: a preflight is an `OPTIONS`, which the route of a `PUT` never sees.
 * Around the routes it answers a preflight before any route, and so before the security of an endpoint, which a browser
 * does not send a credential to anyway.
 *
 * A **preflight** is an `OPTIONS` with `Origin` and `Access-Control-Request-Method` (Fetch, 3.3.2). For an origin of [origins],
 * a method that is `GET`, `HEAD`, `POST` or one of [methods], and request headers that are all among [headers], it is answered
 * with 204 and what the browser checks: the origin, the methods, the headers, [credentials] and [maxAge]. Any other preflight
 * is answered with 403 and none of them, which the browser reports as a refusal. An `OPTIONS` without
 * `Access-Control-Request-Method` is no preflight, and goes to the routes like any request.
 *
 * Any other request goes to the routes. A response to an origin of [origins] names it in `Access-Control-Allow-Origin`, with
 * `Access-Control-Allow-Credentials` when [credentials] is true and the names of [exposed], which a page reads only when they are
 * listed. That is so for every status, a 401 or a 500 that a handler answers included. A response to another origin is sent
 * without them, and the browser keeps it from the page. A handler that throws has no response, and what the engine answers
 * then (a 500, as a 400 or a 413 that the engine makes itself) is not given these headers.
 *
 * The origin is named as the request said it, and never as `*`, so [credentials] works with any [origins]. As a result an answer
 * depends on `Origin`, and every response gets `Vary: Origin` (Fetch, "CORS protocol and HTTP caches"), unless it varies
 * on `Origin` or on `*` already. A response that names an origin itself is left so, and a header of this middleware that a
 * response has already is not added again: a browser reads two `Access-Control-Allow-Credentials` as `true, true`, which fails.
 *
 * A method compares with its case (RFC 9110, 9.1), a header name without (RFC 9110, 5.1). A name in [headers] is needed for every
 * header that a page sets beyond the CORS-safelisted ones (Fetch, 2.2.2): `Authorization`, and `Content-Type` for any type
 * but a form's or `text/plain`, so for JSON. There is no wildcard: a name in [headers] or [exposed] is a token, and [maxAge]
 * is finite and not negative, or the middleware is not made.
 *
 * An origin is what [originOrNull] reads: `http` or `https`. `Origin: null`, which a sandboxed page, a file or a strict
 * `Referrer-Policy` sends, is no origin of [origins], and neither is one of another scheme, as `capacitor://localhost`.
 */
fun cors(
    origins: Set<Origin>,
    methods: Set<Method> = [],
    headers: Set<String> = [],
    exposed: Set<String> = [],
    credentials: Boolean = false,
    maxAge: Duration? = null,
): Middleware = cors(methods, headers, exposed, credentials, maxAge) { it in origins }

/**
 * As the other [cors], for origins that are a rule. A rule names the scheme and the port as well as the host, or it lets in
 * every port: `cors(methods = [PUT]) { it.secure && it.port == it.scheme.defaultPort && it.host.endsWith(".example.com") }`.
 */
fun cors(
    methods: Set<Method> = [],
    headers: Set<String> = [],
    exposed: Set<String> = [],
    credentials: Boolean = false,
    maxAge: Duration? = null,
    allowed: (Origin) -> Boolean,
): Middleware {
    for (name in headers + exposed) require(name.isNotEmpty() && name.all { it.isTokenChar() } && name != "*") {
        "`$name` is not the name of one header: a name is a token (RFC 9110, 5.6.2), and `*` is a wildcard, which cors does not send."
    }
    require(maxAge == null || (maxAge.isFinite() && !maxAge.isNegative())) { "A max age is finite and not negative, and this is $maxAge." }
    val allowedHeaders = headers.mapTo(HashSet()) { it.lowercase() }
    // What a preflight says is allowed does not depend on the request: it is written once.
    val preflight = Headers.Builder().apply {
        if (credentials) add(AccessControlAllowCredentials, "true")
        if (methods.isNotEmpty()) add(AccessControlAllowMethods, methods.joinToString(", ") { it.name })
        if (headers.isNotEmpty()) add(AccessControlAllowHeaders, headers.joinToString(", "))
        if (maxAge != null) add(AccessControlMaxAge, maxAge.inWholeSeconds.toString())
        add(Vary, PREFLIGHT_VARY)
    }.build()

    fun allowsOrigin(origin: String): Boolean = originOrNull(origin)?.let(allowed) ?: false

    fun allowsMethod(method: String): Boolean = method == "GET" || method == "HEAD" || method == "POST" || methods.any { it.name == method }

    // Browsers send the names lowercase and sorted (Fetch, 2.2.2), joined with "," (4.8): spaces are allowed anyway, and empty
    // items skipped. A proxy may split the list into more than one field.
    fun allowsHeaders(requested: List<String>): Boolean =
        requested.all { field -> field.split(',').all { name -> name.trim().let { it.isEmpty() || it.lowercase() in allowedHeaders } } }

    return { next ->
        { request ->
            val origin = request.headers[ORIGIN]
            val method = request.headers[AccessControlRequestMethod]
            if (origin != null && method != null && request.method == Method.OPTIONS) {
                if (allowsOrigin(origin) && allowsMethod(method) && allowsHeaders(request.headers.all(AccessControlRequestHeaders))) {
                    Response(Status.NoContent, preflight + (AccessControlAllowOrigin to origin))
                } else {
                    Response(Status.Forbidden, [Vary to PREFLIGHT_VARY])
                }
            } else {
                val response = next(request)
                val headers = varied(response.headers)
                if (origin == null || AccessControlAllowOrigin in headers || !allowsOrigin(origin)) {
                    response.copy(headers = headers)
                } else {
                    val named = Headers.Builder().apply {
                        addAll(headers)
                        add(AccessControlAllowOrigin, origin)
                        if (credentials && AccessControlAllowCredentials !in headers) add(AccessControlAllowCredentials, "true")
                        if (exposed.isNotEmpty() && AccessControlExposeHeaders !in headers) add(AccessControlExposeHeaders, exposed.joinToString(", "))
                    }.build()
                    response.copy(headers = named)
                }
            }
        }
    }
}

private const val ORIGIN = HeaderName.Origin
private const val PREFLIGHT_VARY = "$ORIGIN, $AccessControlRequestMethod, $AccessControlRequestHeaders"

/** [headers] with `Vary: Origin`, unless they vary on `Origin` or on everything already (RFC 9110, 12.5.5). */
private fun varied(headers: Headers): Headers {
    val already = headers.all(Vary).any { field -> field.split(',').any { it.trim().let { name -> name == "*" || name.equals(ORIGIN, ignoreCase = true) } } }
    return if (already) headers else headers + (Vary to ORIGIN)
}
