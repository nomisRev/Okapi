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
// What Ktor, http4k, Spring, Go's rs/cors, ASP.NET Core and tower-http do was compared in issues/36-cors.md: the choices below
// are what they agree on, and the standard where they differ.

/**
 * Lets a page of one of [origins] read the responses of these routes, which a browser refuses without it:
 * `routes(…).with(cors(origins = [Origin("https://app.example.com")], methods = [PUT, DELETE], headers = [HeaderName.Authorization]))`.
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
 * Any other request with an origin that is not of [origins] is answered with 403, and reaches no route: a browser sends a form's
 * `POST` from another site without a preflight, and its refusal to show the answer to the page would come after the handler ran.
 * The Fetch standard allows this answer (3.3.3), and Ktor and Spring give it. A request from the server's own origin, which a
 * browser sends with `Origin` too, is no cross-origin request and goes to the routes: the server's origin is [Request.origin], what
 * `Host` says, so behind a proxy that changes `Host` or the scheme the origin of the pages is put in [origins]. A request without
 * `Origin` does not come from a page in a browser, and goes to the routes as it is.
 *
 * A response to an origin of [origins] names it in
 * `Access-Control-Allow-Origin`, with `Access-Control-Allow-Credentials` when [credentials] is true and the names of
 * [exposed], which a page reads only when they are listed. That is so for every status, a 401 or a 500 that a handler
 * answers included. A handler that throws has no response, and the engine's 500 is not given these headers.
 *
 * The origin is named as the request said it, and never as `*`, so [credentials] works with any [origins]. As a result an answer
 * depends on `Origin`, and every response gets `Vary: Origin` (Fetch, "CORS protocol and HTTP caches"), unless it varies
 * on `Origin` or on `*` already. A response that says `Access-Control-Allow-Origin` itself is left as it is.
 *
 * A method compares with its case (RFC 9110, 9.1), a header name without (RFC 9110, 5.1). A name in [headers] is needed for every
 * header that a page sets beyond the few that the standard lets through, `Authorization` included: there is no wildcard.
 * `Origin: null`, which a sandboxed page or a file sends, is no origin of [origins].
 */
fun cors(
    origins: Set<Origin>,
    methods: Set<Method> = [],
    headers: Set<String> = [],
    exposed: Set<String> = [],
    credentials: Boolean = false,
    maxAge: Duration? = null,
): Middleware = cors(methods, headers, exposed, credentials, maxAge) { it in origins }

/** As the other [cors], for origins that are a rule: `cors(methods = [PUT]) { it.secure && it.host.endsWith(".example.com") }`. */
fun cors(
    methods: Set<Method> = [],
    headers: Set<String> = [],
    exposed: Set<String> = [],
    credentials: Boolean = false,
    maxAge: Duration? = null,
    allowed: (Origin) -> Boolean,
): Middleware {
    val allowedHeaders = headers.mapTo(HashSet()) { it.lowercase() }
    // What a preflight says is allowed does not depend on the request: it is written once.
    val preflight = Headers.Builder().apply {
        if (credentials) add(AccessControlAllowCredentials, "true")
        if (methods.isNotEmpty()) add(AccessControlAllowMethods, methods.joinToString(", ") { it.name })
        if (headers.isNotEmpty()) add(AccessControlAllowHeaders, headers.joinToString(", "))
        if (maxAge != null) add(AccessControlMaxAge, maxAge.inWholeSeconds.toString())
        add(Vary, "$ORIGIN, $AccessControlRequestMethod, $AccessControlRequestHeaders")
    }.build()
    val actual = Headers.Builder().apply {
        if (credentials) add(AccessControlAllowCredentials, "true")
        if (exposed.isNotEmpty()) add(AccessControlExposeHeaders, exposed.joinToString(", "))
    }.build()

    fun allowsOrigin(origin: String): Boolean = originOrNull(origin)?.let(allowed) ?: false

    fun allowsMethod(method: String): Boolean = method == "GET" || method == "HEAD" || method == "POST" || methods.any { it.name == method }

    // Browsers send the names lowercase, sorted and joined with "," (Fetch, 4.8): spaces are allowed anyway, and empty items skipped.
    fun allowsHeaders(requested: List<String>): Boolean =
        requested.all { field -> field.split(',').all { name -> name.trim().let { it.isEmpty() || it.lowercase() in allowedHeaders } } }

    return { next ->
        cors@{ request ->
            val origin = request.headers[ORIGIN]
            val method = request.headers[AccessControlRequestMethod]
            if (origin != null && method != null && request.method == Method.OPTIONS) {
                if (allowsOrigin(origin) && allowsMethod(method) && allowsHeaders(request.headers.all(AccessControlRequestHeaders))) {
                    Response(Status.NoContent, preflight + (AccessControlAllowOrigin to origin))
                } else {
                    Response(Status.Forbidden, [Vary to "$ORIGIN, $AccessControlRequestMethod, $AccessControlRequestHeaders"])
                }
            } else {
                val crossing = origin != null && (request.origin == null || originOrNull(origin) != request.origin)
                if (crossing && !allowsOrigin(origin)) return@cors Response(Status.Forbidden, [Vary to ORIGIN])
                val response = next(request)
                when {
                    AccessControlAllowOrigin in response.headers -> response
                    crossing -> response.copy(headers = varied(response.headers) + (AccessControlAllowOrigin to origin) + actual)
                    else -> response.copy(headers = varied(response.headers))
                }
            }
        }
    }
}

private const val ORIGIN = HeaderName.Origin

/** [headers] with `Vary: Origin`, unless they vary on `Origin` or on everything already (RFC 9110, 12.5.5). */
private fun varied(headers: Headers): Headers {
    val already = headers.all(Vary).any { field -> field.split(',').any { it.trim().let { name -> name == "*" || name.equals(ORIGIN, ignoreCase = true) } } }
    return if (already) headers else headers + (Vary to ORIGIN)
}
