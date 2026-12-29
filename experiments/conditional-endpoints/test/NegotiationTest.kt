package comparison

import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class NegotiationTest {
    private val request = Request(Method.GET, ["catalogues", "flowers"])
    private val gzip = "Accept-Encoding" to "gzip"
    private val refused = "Accept-Encoding" to "identity;q=0, *;q=0"
    private val wildcard = "If-None-Match" to "*"

    @Test
    fun `missing shops take precedence over a wildcard and refused coding`() = runTest {
        for (make in variants) {
            val store = Store()
            val app = routes(make(store))
            val reply = app(request.copy(path = ["catalogues", "missing"], headers = [refused, wildcard]))
            assertEquals(Status.NotFound, reply.status)
            assertEquals(0, store.renders)
        }
    }

    @Test
    fun `the current and transformed controls both decide too early`() = runTest {
        for (make in listOf(::explicitRoute, ::transformedRoute)) {
            val app = routes(make(Store()))
            assertEquals(Status.NotAcceptable, app(request.copy(headers = [refused])).status)
            // Observations at the pinned revision. These are deliberately negative controls.
            assertEquals(Status.NotModified, app(request.copy(headers = [refused, wildcard])).status)
            val full = app(request.copy(headers = [gzip]))
            assertContains(full.headers.all("Vary"), "Accept-Encoding")
            val match = app(request.copy(headers = [gzip, wildcard]))
            assertEquals(Status.NotModified, match.status)
            assertEquals(["Accept-Language"], match.headers.all("Vary"))
        }
    }

    @Test
    fun `selection before evaluation preserves 406 and Vary without rendering on a hit`() = runTest {
        for (make in listOf(::scopedRoute, ::versionedRoute, ::directRoute)) {
            val store = Store()
            val app = routes(make(store))
            assertEquals(Status.NotAcceptable, app(request.copy(headers = [refused, wildcard])).status)
            val full = app(request.copy(headers = [gzip]))
            assertEquals(Status.Ok, full.status)
            assertEquals("gzip", full.headers["Content-Encoding"])
            val tag = assertNotNull(full.headers["ETag"])
            val match = app(request.copy(headers = [gzip, "If-None-Match" to tag]))
            assertEquals(Status.NotModified, match.status)
            assertEquals(Content.Empty, match.body)
            assertEquals(tag, match.headers["ETag"])
            assertEquals("Accept-Language, Accept-Encoding", match.headers["Vary"])
            assertEquals(full.headers.all("Vary"), match.headers.all("Vary"))
            assertEquals(1, store.renders)
        }
    }

    @Test
    fun `a strong identity tag cannot validate a gzip body`() = runTest {
        for (make in listOf(::scopedRoute, ::versionedRoute, ::directRoute)) {
            val app = routes(make(Store().apply { strong = true }))
            val tag = assertNotNull(app(request).headers["ETag"])
            val encoded = app(request.copy(headers = [gzip, "If-None-Match" to tag]))
            assertEquals(Status.Ok, encoded.status)
            assertNull(encoded.headers["ETag"])
            assertEquals("gzip", encoded.headers["Content-Encoding"])
        }
    }

    @Test
    fun `suspending render completes inside the transaction with the scoped responder`() = runTest {
        val store = Store()
        val app = routes(scopedRoute(store))
        assertEquals(Status.Ok, app(request).status)
        assertEquals(Status.NotModified, app(request.copy(headers = [wildcard])).status)
        assertEquals(Status.NotAcceptable, app(request.copy(headers = [refused])).status)
        assertEquals(3, store.closed)
        assertEquals(1, store.renders)
    }

    @Test
    fun `a render that raises is skipped on 304 and raises within the endpoint on a miss`() = runTest {
        val route = catalogue.versioned(Failure.Unacceptable) {
            Representation(EntityTag.weak("v1"), lifetime, vary) { raise(Failure.Missing) }
        }
        val app = routes(route)
        assertEquals(Status.NotModified, app(request.copy(headers = [wildcard])).status)
        assertEquals(Status.NotFound, app(request).status)
    }

    @Test
    fun `a deferred representation can outlive the transaction and the hit conceals it`() = runTest {
        val store = Store()
        val route = catalogue.versioned(Failure.Unacceptable) { input ->
            store.transaction(input) { view ->
                Representation(view.etag, lifetime, vary) { view.render() }
            }
        }
        val app = routes(route)
        assertEquals(Status.NotModified, app(request.copy(headers = [wildcard])).status)
        val read = catalogue.client(HttpClient(app))
        val error = assertFailsWith<IllegalStateException> { either { read(flowers) } }
        assertEquals("The read transaction is closed", error.message)
        assertEquals(2, store.closed)
    }
}
