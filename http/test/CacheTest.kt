package http.cache

import http.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class CacheTest {
    private val clock = object : Clock {
        var instant = Instant.parse("2026-12-19T12:02:00Z")
        override fun now() = instant
    }
    private val get = Request(Method.GET, ["a"])
    private val fresh = "Cache-Control" to "max-age=20"

    @Test
    fun `ordinary endpoints reuse a body and a matching 304 updates age and freshness`() = runTest {
        val modified = "Sun, 06 Nov 1994 08:49:37 GMT"
        var calls = 0
        val client = HttpClient { request ->
            if (++calls == 1) Response(Status.Ok, ["ETag" to "\"one\"", "Vary" to "Accept",
                "Last-Modified" to modified, fresh], Content("first"))
            else {
                assertEquals(if (calls == 2) "\"one\"" else "W/\"one\"", request.headers["If-None-Match"])
                assertEquals(modified, request.headers["If-Modified-Since"])
                assertEquals("no-cache", request.headers["Cache-Control"])
                Response(Status.NotModified, ["ETag" to "W/\"one\"", "Cache-Control" to "max-age=10", "Age" to "3"])
            }
        }.with(cache(clock = clock))
        val read = Endpoint(Method.GET, "catalogue", ok(text())).client(client)
        assertEquals("first", read())
        clock.instant += 19.seconds
        assertEquals("first", read())
        assertEquals(1, calls)
        clock.instant += 1.seconds
        assertEquals("first", read())
        clock.instant += 6.seconds
        assertEquals("first", read())
        assertEquals(2, calls)
        clock.instant += 1.seconds
        assertEquals("first", read())
        assertEquals(3, calls)
    }

    @Test
    fun `only the replacement exchange contributes to its response delay`() = runTest {
        var calls = 0
        val client = HttpClient { request ->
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
                    Response(Status.Ok, [fresh, "Age" to "2"], Content("new"))
                }
            }
        }.with(cache(clock = clock))
        client(get)
        assertEquals("new", client(get).body.decodeToString())
        assertEquals("3", client(get).headers["Age"])
        assertEquals(3, calls)
    }

    @Test
    fun `origin query variant and client installation all scope a validator`() = runTest {
        val installed = cache()
        var calls = 0
        val raw = HttpClient {
            assertNull(it.headers["If-None-Match"])
            Response(Status.Ok, [fresh, "Vary" to "Accept-Language", "ETag" to "\"one\""], Content((++calls).toString()))
        }
        val client = raw.with(installed)
        val en = get.copy(headers = ["Accept-Language" to "en"])
        val fr = get.copy(headers = ["accept-language" to "fr"])
        client(en)
        client(en)
        client(fr)
        client(fr.copy(query = ["x" to "1"]))
        client(fr.copy(origin = Origin("https://example.com")))
        client(fr.copy(path = ["b"]))
        raw.with(installed)(fr)
        assertEquals(6, calls)
    }

    @Test
    fun `one use responses and credentialed or conditional requests pass through`() = runTest {
        for (field in ["Cache-Control" to "no-store", "Vary" to "*", "Set-Cookie" to "test=1", "Content-Range" to "bytes 0-0/2"]) {
            var calls = 0
            val client = HttpClient {
                calls++
                assertNull(it.headers["If-None-Match"])
                Response(Status.Ok, [field, fresh, "ETag" to "\"one\""], Content("once"))
            }.with(cache())
            repeat(2) { client(get) }
            assertEquals(2, calls)
        }
        var calls = 0
        val client = HttpClient { calls++; Response(Status.Ok, [fresh], Content("yes")) }.with(cache())
        val offline = get.copy(headers = ["Cache-Control" to "only-if-cached"])
        assertEquals(Status.GatewayTimeout, client(offline).status)
        client(get)
        assertEquals(Status.Ok, client(offline).status)
        for (name in ["Authorization", "Cookie", "If-Match", "If-None-Match", "Range"])
            client(get.copy(headers = [name to "x"]))
        client(get.copy(headers = ["Cache-Control" to "no-store"]))
        assertEquals(7, calls)
    }

    @Test
    fun `a 304 counts transit once and keeps request directives`() = runTest {
        var calls = 0
        val client = HttpClient { request ->
            if (++calls == 1) Response(Status.Ok, ["ETag" to "\"one\""], Content("first"))
            else {
                assertContains(request.headers.all("Cache-Control"), "no-transform")
                clock.instant += 2.seconds
                Response(Status.NotModified, ["ETag" to "\"one\"", "Age" to "3", fresh])
            }
        }.with(cache(clock = clock))
        client(get)
        val validated = client(get.copy(headers = ["Cache-Control" to "no-transform"]))
        assertEquals("5", validated.headers["Age"])
        clock.instant += 1.seconds
        assertEquals("6", client(get).headers["Age"])
        assertEquals(2, calls)
    }

    @Test
    fun `no-cache validates immediately and no-store on a 304 retires the entry`() = runTest {
        var calls = 0
        val client = HttpClient { request ->
            when (++calls) {
                1 -> Response(Status.Ok, [fresh, "Cache-Control" to "no-cache", "ETag" to "\"1\""], Content("v1"))
                2 -> {
                    assertEquals("\"1\"", request.headers["If-None-Match"])
                    Response(Status.NotModified, ["Cache-Control" to "no-store", "ETag" to "\"1\""])
                }
                else -> {
                    assertNull(request.headers["If-None-Match"])
                    Response(Status.Ok, [fresh], Content("v2"))
                }
            }
        }.with(cache())
        repeat(2) { assertEquals("v1", client(get).body.decodeToString()) }
        assertEquals("v2", client(get).body.decodeToString())
        assertEquals(3, calls)
    }

    @Test
    fun `memory storage evicts the least recently used target`() = runTest {
        var calls = 0
        val client = HttpClient { calls++; Response(Status.Ok, [fresh], Content("ok")) }.with(cache(memoryCache(2)))
        for (path in ["a", "b", "a", "c", "a", "b"]) client(get.copy(path = [path]))
        assertEquals(4, calls)
    }

    @Test
    fun `successful writes invalidate even a GET which is still loading`() = runTest {
        val started = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var calls = 0
        val client = HttpClient {
            if (it.method == Method.GET && ++calls == 1) {
                started.complete(Unit)
                resume.await()
            }
            Response(Status.Ok, [fresh], Content("ok"))
        }.with(cache())
        val first = async { client(get) }
        started.await()
        client(get.copy(method = Method.PUT))
        resume.complete(Unit)
        first.await()
        client(get)
        client(get)
        assertEquals(2, calls)
        client(get.copy(method = Method.DELETE))
        client(get)
        assertEquals(3, calls)
    }

    @Test
    fun `only a complete stream within the byte limit is published`() = runTest {
        for (limit in [1, 2]) {
            var calls = 0
            val client = HttpClient {
                calls++
                Response(Status.Ok, [fresh], Content(flow {
                    emit("a".encodeToByteString())
                    if (calls == 2) error("truncated")
                    emit("b".encodeToByteString())
                }))
            }.with(cache(maxBodyBytes = limit))
            client.exchange(get) { it.body.chunks().first() }
            assertFailsWith<IllegalStateException> { client(get) }
            repeat(2) { assertEquals("ab", client(get).body.decodeToString()) }
            assertEquals(if (limit == 1) 4 else 3, calls)
        }
    }
}
