package http.cache

import http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class CaffeineTest {
    @Test
    fun `a private client reads and invalidates stored responses`() = runTest {
        var calls = 0
        val client = HttpClient {
            Response(Status.Ok, ["Cache-Control" to "max-age=60"], Content((++calls).toString()))
        }.with(cache(caffeineCache(10)))
        val request = Request(Method.GET, ["catalogue"])
        repeat(2) { assertEquals("1", client(request).body.decodeToString()) }
        client(request.copy(method = Method.PUT))
        assertEquals("3", client(request).body.decodeToString())
    }
}
