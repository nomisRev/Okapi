package http.cache

import http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class RevalidatingGetTest {
    private val clock = object : Clock {
        var instant = Instant.parse("2026-12-19T12:02:00Z")
        override fun now() = instant
    }

    @Test
    fun `a text GET keeps its variant and updates freshness without replacing the body`() = runTest {
        val modified = "Sun, 06 Nov 1994 08:49:37 GMT"
        val client = HttpClient { request ->
            if (request.headers["If-None-Match"] == null)
                Response(Status.Ok, ["ETag" to "\"one\"", "Vary" to "Accept", "Last-Modified" to modified,
                    "Cache-Control" to "max-age=20"], Content("first"))
            else {
                assertEquals("\"one\"", request.headers["If-None-Match"])
                assertEquals(modified, request.headers["If-Modified-Since"])
                assertEquals("no-cache", request.headers["Cache-Control"])
                Response(Status.NotModified, ["ETag" to "W/\"one\"", "Cache-Control" to "max-age=10", "Age" to "3"])
            }
        }
        val read = RevalidatingGet(client, "catalogue", text(), clock)
        val first = read()
        assertEquals("first", first.replacement)
        assertEquals(20.seconds, first.freshness)
        val next = read(first.metadata)
        assertNull(next.replacement)
        assertEquals("W/\"one\"", next.metadata.tag)
        assertEquals(modified, next.metadata.modified)
        assertEquals<List<String>>(["Accept"], next.metadata.vary)
        assertEquals(10.seconds, next.freshness)
        assertEquals(3.seconds, next.age)
    }

    @Test
    fun `only the replacement exchange contributes to its response delay`() = runTest {
        var calls = 0
        val read = RevalidatingGet(HttpClient { request ->
            when (++calls) {
                1 -> Response(Status.Ok, ["ETag" to "\"old\""], Content("first"))
                2 -> {
                    clock.instant += 7.seconds
                    Response(Status.NotModified, ["ETag" to "\"other\""])
                }
                else -> {
                    assertNull(request.headers["If-None-Match"])
                    assertEquals("no-cache", request.headers["Cache-Control"])
                    clock.instant += 1.seconds
                    Response(Status.Ok, ["Age" to "2"], Content("new"))
                }
            }
        }, "catalogue", text(), clock)
        val result = read(read().metadata)
        assertEquals("new", result.replacement)
        assertNull(result.metadata.tag)
        assertEquals(3.seconds, result.age)
        assertEquals(3, calls)
    }

    @Test
    fun `a one use response never supplies a validator`() = runTest {
        for (field in ["Cache-Control" to "no-store", "Vary" to "*"]) {
            val read = RevalidatingGet(HttpClient {
                assertNull(it.headers["If-None-Match"])
                Response(Status.Ok, [field, "ETag" to "\"one\""], Content("once"))
            }, "catalogue", text())
            val first = read()
            assertTrue(first.metadata.singleUse)
            assertEquals("once", read(first.metadata).replacement)
        }
    }

    @Test
    fun `HTTP dates include the obsolete formats`() {
        assertEquals(Instant.parse("1994-11-06T08:49:37Z"), httpDate("Sunday, 06-Nov-94 08:49:37 GMT", clock.instant))
        assertEquals(clock.instant, httpDate("Sat, 19 Dec 2026 12:02:00 GMT", clock.instant))
        assertEquals(clock.instant, httpDate("Sat Dec 19 12:02:00 2026", clock.instant))
        assertNull(httpDate("invalid", clock.instant))
    }
}
