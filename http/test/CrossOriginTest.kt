package http

import http.Method.DELETE
import http.Method.GET
import http.Method.HEAD
import http.Method.OPTIONS
import http.Method.POST
import http.Method.PUT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.decodeToString

// The cases follow the order of the rules of Go's CrossOriginProtection.Check (src/net/http/csrf.go).
class CrossOriginTest {
    private val own = Origin("https://api.example.com")
    private var reached = 0
    private val handler: HttpHandler = { reached++; Response(Status.Ok) }
    private val protected = handler.with(crossOriginProtection())

    private fun request(method: Method, vararg headers: Pair<String, String>, origin: Origin? = own, path: List<String> = ["users"]): Request =
        Request(method, path, headers = Headers.Builder().apply { headers.forEach { [name, value] -> add(name, value) } }.build(), origin = origin)

    private suspend fun HttpHandler.status(request: Request): Status = this(request).status

    @Test
    fun `a safe method goes to the routes whatever it says`() = runTest {
        for (method in [GET, HEAD, OPTIONS, Method.TRACE, Method.QUERY]) {
            assertEquals(Status.Ok, protected.status(request(method, HeaderName.SecFetchSite to "cross-site", HeaderName.Origin to "https://evil.example.com")), method.name)
        }
    }

    @Test
    fun `Sec-Fetch-Site decides when it is there`() = runTest {
        for (site in ["same-origin", "none"]) {
            // Origin: null is what a page of the same origin sends under Referrer-Policy: no-referrer.
            assertEquals(Status.Ok, protected.status(request(POST, HeaderName.SecFetchSite to site, HeaderName.Origin to "null")), site)
        }
        for (site in ["same-site", "cross-site", "anything"]) {
            // Origin is not looked at: Sec-Fetch-Site says more.
            val response = protected(request(PUT, HeaderName.SecFetchSite to site, HeaderName.Origin to own.toString()))
            assertEquals(Status.Forbidden, response.status, site)
            assertEquals("text/plain; charset=utf-8", response.headers[HeaderName.ContentType])
        }
        assertEquals(2, reached)
    }

    @Test
    fun `without Sec-Fetch-Site the host of Origin is compared with the server's`() = runTest {
        assertEquals(Status.Ok, protected.status(request(POST)))
        assertEquals(Status.Ok, protected.status(request(POST, HeaderName.Origin to "https://api.example.com")))
        // Behind a proxy that ends TLS the server sees http: the scheme is not compared, as in Go.
        assertEquals(Status.Ok, protected.status(request(POST, HeaderName.Origin to "https://api.example.com", origin = Origin("http://api.example.com"))))
        for (origin in ["https://evil.example.com", "https://api.example.com:8443", "null", "capacitor://localhost"]) {
            assertEquals(Status.Forbidden, protected.status(request(DELETE, HeaderName.Origin to origin)), origin)
        }
        assertEquals(Status.Forbidden, protected.status(request(POST, HeaderName.Origin to "https://api.example.com", origin = null)))
        assertEquals(3, reached)
    }

    @Test
    fun `a trusted origin or an exempt request is let in`() = runTest {
        val idp = "https://idp.example.com"
        val callback = Endpoint(POST, "oauth" / Path.int("provider"), ok(text()))
        val excused = handler.with(crossOriginProtection(trusted = [Origin(idp)], exempt = [callback]))
        assertEquals(Status.Ok, excused.status(request(POST, HeaderName.SecFetchSite to "cross-site", HeaderName.Origin to idp)))
        assertEquals(Status.Ok, excused.status(request(POST, HeaderName.Origin to idp)))
        assertEquals(Status.Ok, excused.status(request(POST, HeaderName.SecFetchSite to "cross-site", HeaderName.Origin to "null", path = ["oauth", "7"])))
        // The method, and a capture that parses, are part of the operation.
        assertEquals(Status.Forbidden, excused.status(request(PUT, HeaderName.SecFetchSite to "cross-site", path = ["oauth", "7"])))
        assertEquals(Status.Forbidden, excused.status(request(POST, HeaderName.SecFetchSite to "cross-site", path = ["oauth", "x"])))
        assertEquals(Status.Forbidden, excused.status(request(POST, HeaderName.SecFetchSite to "cross-site", HeaderName.Origin to "https://evil.example.com")))
        assertEquals(Status.Forbidden, excused.status(request(POST, HeaderName.SecFetchSite to "cross-site", path = ["oauth"])))
        assertEquals(3, reached)
    }

    @Test
    fun `an empty Sec-Fetch-Site or Origin is as none`() = runTest {
        assertEquals(Status.Ok, protected.status(request(POST, HeaderName.SecFetchSite to "")))
        assertEquals(Status.Ok, protected.status(request(POST, HeaderName.SecFetchSite to "", HeaderName.Origin to "https://api.example.com")))
        assertEquals(Status.Ok, protected.status(request(POST, HeaderName.Origin to "")))
        assertEquals(Status.Forbidden, protected.status(request(POST, HeaderName.SecFetchSite to "", HeaderName.Origin to "https://evil.example.com")))
    }

    @Test
    fun `a refusal says why and is not sniffed`() = runTest {
        val response = protected(request(POST, HeaderName.SecFetchSite to "cross-site"))
        assertEquals("nosniff", response.headers[HeaderName.XContentTypeOptions])
        assertEquals("A cross-origin request, as Sec-Fetch-Site says.", (response.body as Content.Bytes).bytes.decodeToString())
    }

    @Test
    fun `an origin that cors lets write is trusted as well or its writes are refused`() = runTest {
        val app = Origin("https://app.example.com")
        val write = request(PUT, HeaderName.SecFetchSite to "same-site", HeaderName.Origin to app.toString())
        // Configured apart, as Go and Django keep them: the preflight passes and the PUT is refused, with cors outside so
        // that the page can read the refusal.
        val apart = handler.with(cors(origins = [app], methods = [PUT]), crossOriginProtection())
        val refused = apart(write)
        assertEquals(Status.Forbidden, refused.status)
        assertEquals(app.toString(), refused.headers[HeaderName.AccessControlAllowOrigin])
        assertEquals(Status.Ok, handler.with(cors(origins = [app], methods = [PUT]), crossOriginProtection(trusted = [app])).status(write))
        assertEquals(1, reached)
    }

    @Test
    fun `an endpoint that is secured with a cookie refuses what another site made the browser send`() = runTest {
        val session = Security.apiKey(Cookie.string("session"))
        val users = Authentication<String, String, Nothing>(session) { cookie -> cookie }
        val remove = Endpoint(DELETE, "users", case(Status.NoContent)).secured(session).server(users) { _ -> reached++; Status.NoContent }
        val list = Endpoint(GET, "users", case(Status.NoContent)).secured(session).server(users) { _ -> reached++; Status.NoContent }
        val app = routes(remove, list)
        val cookie = "Cookie" to "session=s1"
        assertEquals(Status.Forbidden, app.status(request(DELETE, cookie, HeaderName.SecFetchSite to "cross-site")))
        assertEquals(Status.Forbidden, app.status(request(DELETE, cookie, HeaderName.SecFetchSite to "same-site")))
        assertEquals(Status.Forbidden, app.status(request(DELETE, cookie, HeaderName.Origin to "https://evil.example.com")))
        assertEquals(0, reached)
        // The page of the server itself, a client that is no browser, and a request that is safe.
        assertEquals(Status.NoContent, app.status(request(DELETE, cookie, HeaderName.SecFetchSite to "same-origin")))
        assertEquals(Status.NoContent, app.status(request(DELETE, cookie)))
        assertEquals(Status.NoContent, app.status(request(GET, cookie, HeaderName.SecFetchSite to "cross-site")))
        assertEquals(3, reached)
        // An origin that is trusted may. A key in a header is not sent by a browser itself, and has no such rule.
        val front = Security.apiKey(Cookie.string("session"), trusted = [Origin("https://app.example.com")])
        val trusting = routes(Endpoint(DELETE, "users", case(Status.NoContent)).secured(front).server(Authentication<String, String, Nothing>(front) { it }) { _ -> Status.NoContent })
        assertEquals(Status.NoContent, trusting.status(request(DELETE, cookie, HeaderName.SecFetchSite to "same-site", HeaderName.Origin to "https://app.example.com")))
        assertEquals(Status.Forbidden, trusting.status(request(DELETE, cookie, HeaderName.SecFetchSite to "same-site", HeaderName.Origin to "https://evil.example.com")))
        val key = Security.apiKey(Header.string("X-Api-Key"))
        val keyed = routes(Endpoint(DELETE, "users", case(Status.NoContent)).secured(key).server(Authentication<String, String, Nothing>(key) { it }) { _ -> Status.NoContent })
        assertEquals(Status.NoContent, keyed.status(request(DELETE, "X-Api-Key" to "k", HeaderName.SecFetchSite to "cross-site")))
        assertEquals(true, runCatching { Security.apiKey(Header.string("X-Api-Key"), trusted = [own]) }.exceptionOrNull() is IllegalArgumentException)
    }
}
