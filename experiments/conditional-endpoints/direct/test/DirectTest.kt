package comparison

import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.ReadRequest
import http.cache.experiment.direct.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest

class DirectTest {
    private val request = Request(Method.GET, ["catalogues", "flowers"])

    @Test
    fun `one operation accepts both handlers and every client`() = runTest {
        val info = ApiInfo("Shops", "1")
        assertEquals(openApi(info, [explicit]), openApi(info, [direct]))
        for (make in listOf(::identityRoute, ::directRoute)) {
            val store = Store()
            val route = make(store)
            assertSame(direct, route.operation)
            val client = HttpClient(routes(route)).with(cache())
            val read = direct.valueClient(client)
            val check = direct.conditionalClient(client)
            val raw = direct.client(client)
            repeat(2) { assertEquals(expected, either { read(flowers) }.getOrNull()) }
            assertEquals(1, store.lookups)
            val conditions = Conditions(ifNoneMatch = EntityTags.Any)
            assertIs<Conditional.NotModified>(either { check(flowers, conditions) }.getOrNull())
            assertIs<Conditional.NotModified>(either { raw(ReadRequest(flowers, conditions)) }.getOrNull())
            assertEquals(3, store.closed)
            assertEquals(1, store.renders)
        }
    }

    @Test
    fun `a handler can audit the actual negotiated decision before rendering`() = runTest {
        val store = Store().apply { strong = true }
        val events = mutableListOf<Decision>()
        val app = routes(observedRoute(store) { conditions, selected ->
            assertTrue(conditions.control?.noCache == true)
            assertEquals("gzip", selected.encoding)
            assertNull(selected.metadata.validators.tag)
            events.add(selected.decision)
        })
        val headers: Headers = ["Accept-Encoding" to "gzip", "Cache-Control" to "no-cache"]
        assertEquals(Status.PreconditionFailed, app(request.copy(headers = headers + ("If-Match" to "\"flowers-tulip-1\""))).status)
        assertEquals(Status.NotModified, app(request.copy(headers = headers + ("If-None-Match" to "*"))).status)
        assertEquals(Status.Ok, app(request.copy(headers = headers)).status)
        assertEquals(listOf(Decision.PreconditionFailed, Decision.NotModified, Decision.Proceed), events)
        assertEquals(1, store.renders)
        assertEquals(3, store.closed)
    }

    @Test
    fun `date validators and representation fields survive on the selected 304`() = runTest {
        val modified = Instant.parse("2026-01-01T00:00:00Z")
        val metadata = CacheMetadata(Validators(lastModified = modified), lifetime, vary,
            expires = Instant.parse("2026-01-01T00:01:00Z"), contentLocation = "/en/flowers")
        val route = direct.responding(Failure.Unacceptable) { _, respond -> respond(metadata) { expected } }
        val app = routes(route)
        val full = app(request)
        val date = assertNotNull(full.headers["Last-Modified"])
        val hit = app(request.copy(headers = ["If-Modified-Since" to date]))
        assertEquals(Status.NotModified, hit.status)
        for (name in ["Vary", "Last-Modified", "Content-Location", "Expires", "Cache-Control"]) {
            assertEquals(assertNotNull(full.headers[name]), hit.headers[name])
        }
    }

    @Test
    fun `the returned selection owns the encoder even if the handler considers another`() = runTest {
        val route = direct.responding(Failure.Unacceptable) { _, respond ->
            val selected = respond.select(CacheMetadata(control = lifetime))
            val other = respond.select(CacheMetadata(control = CacheControl("no-transform")))
            assertEquals("identity", other.encoding)
            selected.respond { expected }
        }
        val full = routes(route)(request.copy(headers = ["Accept-Encoding" to "gzip"]))
        assertEquals("gzip", full.headers["Content-Encoding"])
    }
}
