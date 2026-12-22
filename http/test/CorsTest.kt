package http

import http.Method.DELETE
import http.Method.GET
import http.Method.OPTIONS
import http.Method.PUT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest

class CorsTest {
    private val app = "https://app.example.com"
    private var reached = 0

    private val handler: HttpHandler = { request ->
        reached++
        when (request.path.firstOrNull()) {
            "denied" -> Response(Status.Unauthorized, [HeaderName.WwwAuthenticate to "Bearer"])
            "varied" -> Response(Status.Ok, [HeaderName.Vary to "Accept-Encoding, origin"])
            "own" -> Response(Status.Ok, [HeaderName.AccessControlAllowOrigin to "*"])
            else -> Response(Status.Ok, ["X-Total" to "3"])
        }
    }

    private val server = handler.with(
        cors(
            origins = [Origin(app)],
            methods = [PUT, DELETE],
            headers = [HeaderName.Authorization, "X-Trace"],
            exposed = ["X-Total"],
            credentials = true,
            maxAge = 10.minutes,
        ),
    )

    private fun preflight(origin: String, method: String, headers: String? = null): Request =
        Request(
            OPTIONS, ["users"],
            headers = Headers.Builder().apply {
                add(HeaderName.Origin, origin)
                add(HeaderName.AccessControlRequestMethod, method)
                if (headers != null) add(HeaderName.AccessControlRequestHeaders, headers)
            }.build(),
        )

    @Test
    fun `an allowed preflight is answered with what the browser checks and reaches no route`() = runTest {
        val response = server(preflight(app, "PUT", "authorization,x-trace"))
        assertEquals(Status.NoContent, response.status)
        assertEquals(app, response.headers[HeaderName.AccessControlAllowOrigin])
        assertEquals("true", response.headers[HeaderName.AccessControlAllowCredentials])
        assertEquals("PUT, DELETE", response.headers[HeaderName.AccessControlAllowMethods])
        assertEquals("Authorization, X-Trace", response.headers[HeaderName.AccessControlAllowHeaders])
        assertEquals("600", response.headers[HeaderName.AccessControlMaxAge])
        assertEquals("Origin, Access-Control-Request-Method, Access-Control-Request-Headers", response.headers[HeaderName.Vary])
        assertEquals(0, reached)
    }

    @Test
    fun `a preflight for a safelisted method needs no method of its own`() = runTest {
        assertEquals(Status.NoContent, server(preflight(app, "GET", "X-TRACE")).status)
        assertEquals(Status.NoContent, server(preflight(app, "POST", " authorization , ")).status)
    }

    @Test
    fun `a preflight of another origin or method or header is refused with none of the headers`() = runTest {
        for (request in listOf(
            preflight("https://evil.example.com", "PUT"),
            preflight("null", "PUT"),
            preflight(app, "PATCH"),
            preflight(app, "put"),
            preflight(app, "PUT", "authorization,x-other"),
        )) {
            val response = server(request)
            assertEquals(Status.Forbidden, response.status, "$request")
            assertNull(response.headers[HeaderName.AccessControlAllowOrigin])
            assertNull(response.headers[HeaderName.AccessControlAllowMethods])
        }
        assertEquals(0, reached)
    }

    @Test
    fun `an OPTIONS without a requested method goes to the routes`() = runTest {
        val routed = routes(Endpoint(GET, "users", ok(text())).server { "ada" }).with(cors(origins = [Origin(app)]))
        val response = routed(Request(OPTIONS, ["users"], headers = [HeaderName.Origin to app]))
        assertEquals(Status.MethodNotAllowed, response.status)
        assertEquals("GET, HEAD", response.headers[HeaderName.Allow])
        assertEquals(app, response.headers[HeaderName.AccessControlAllowOrigin])
    }

    @Test
    fun `a response to an allowed origin names it whatever its status`() = runTest {
        for (path in listOf("users", "denied")) {
            val response = server(Request(GET, [path], headers = [HeaderName.Origin to app]))
            assertEquals(app, response.headers[HeaderName.AccessControlAllowOrigin])
            assertEquals("true", response.headers[HeaderName.AccessControlAllowCredentials])
            assertEquals("X-Total", response.headers[HeaderName.AccessControlExposeHeaders])
            assertEquals(HeaderName.Origin, response.headers[HeaderName.Vary])
            assertNull(response.headers[HeaderName.AccessControlAllowMethods])
        }
        assertEquals(Status.Unauthorized, server(Request(GET, ["denied"], headers = [HeaderName.Origin to app])).status)
    }

    @Test
    fun `a request of another origin or of none is served without the headers and varies on Origin`() = runTest {
        for (headers in listOf(Headers.Empty, [HeaderName.Origin to "https://evil.example.com"], [HeaderName.Origin to "null"])) {
            val response = server(Request(Method.POST, ["users"], headers = headers))
            assertEquals(Status.Ok, response.status)
            assertEquals(Headers.of("X-Total" to "3", HeaderName.Vary to HeaderName.Origin), response.headers)
        }
        assertEquals(3, reached)
    }

    @Test
    fun `a refused preflight varies on what it was asked`() = runTest {
        assertEquals(
            Headers.of(HeaderName.Vary to "Origin, Access-Control-Request-Method, Access-Control-Request-Headers"),
            server(preflight(app, "PATCH")).headers,
        )
    }

    @Test
    fun `requested headers in more than one field are all checked`() = runTest {
        val two = Request(
            OPTIONS, ["users"],
            headers = [
                HeaderName.Origin to app, HeaderName.AccessControlRequestMethod to "PUT",
                HeaderName.AccessControlRequestHeaders to "authorization", HeaderName.AccessControlRequestHeaders to "x-other",
            ],
        )
        assertEquals(Status.Forbidden, server(two).status)
    }

    @Test
    fun `a middleware with nothing to allow says nothing of it`() = runTest {
        val bare = handler.with(cors(origins = [Origin(app)]))
        val preflighted = bare(preflight(app, "GET")).headers
        assertEquals(listOf(HeaderName.Vary, HeaderName.AccessControlAllowOrigin), (0 until preflighted.size).map(preflighted::name))
        assertEquals(Headers.of("X-Total" to "3", HeaderName.Vary to HeaderName.Origin, HeaderName.AccessControlAllowOrigin to app), bare(Request(GET, ["users"], headers = [HeaderName.Origin to app])).headers)
    }

    @Test
    fun `a header of the handler's own is not sent twice`() = runTest {
        val own: HttpHandler = { Response(Status.Ok, [HeaderName.AccessControlAllowCredentials to "true", HeaderName.Vary to "*"]) }
        val response = own.with(cors(origins = [Origin(app)], credentials = true))(Request(GET, [], headers = [HeaderName.Origin to app]))
        assertEquals(listOf("true"), response.headers.all(HeaderName.AccessControlAllowCredentials))
        assertEquals(listOf("*"), response.headers.all(HeaderName.Vary))
        assertEquals(app, response.headers[HeaderName.AccessControlAllowOrigin])
    }

    @Test
    fun `what cannot be sent is refused when the middleware is made`() {
        for (name in listOf("*", "Authorization, X-Trace", "", "X Trace")) {
            assertFailsWith<IllegalArgumentException>(name) { cors(origins = [Origin(app)], headers = [name]) }
            assertFailsWith<IllegalArgumentException>(name) { cors(origins = [Origin(app)], exposed = [name]) }
        }
        assertFailsWith<IllegalArgumentException> { cors(origins = [Origin(app)], maxAge = (-1).minutes) }
        assertFailsWith<IllegalArgumentException> { cors(origins = [Origin(app)], maxAge = Duration.INFINITE) }
    }

    @Test
    fun `Vary is added once and the handler's own Access-Control-Allow-Origin is kept`() = runTest {
        val varied = server(Request(GET, ["varied"], headers = [HeaderName.Origin to app]))
        assertEquals(listOf("Accept-Encoding, origin"), varied.headers.all(HeaderName.Vary))
        val own = server(Request(GET, ["own"], headers = [HeaderName.Origin to app]))
        assertEquals(Headers.of(HeaderName.AccessControlAllowOrigin to "*", HeaderName.Vary to HeaderName.Origin), own.headers)
    }

    @Test
    fun `origins can be a rule`() = runTest {
        val ruled = handler.with(cors { it.secure && it.port == it.scheme.defaultPort && it.host.endsWith(".example.com") })
        assertEquals("https://a.example.com", ruled(Request(GET, [], headers = [HeaderName.Origin to "https://a.example.com"])).headers[HeaderName.AccessControlAllowOrigin])
        for (other in listOf("http://a.example.com", "https://a.example.com:8443")) {
            assertNull(ruled(Request(GET, [], headers = [HeaderName.Origin to other])).headers[HeaderName.AccessControlAllowOrigin], other)
        }
    }
}
