package http.jwt

import http.*
import http.cache.cache
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class IssuerCacheTest {
    @Test
    fun `a fresh client cache never answers an explicit issuer read`() = runTest {
        var calls = 0
        val client = HttpClient {
            calls++
            assertNull(it.headers["Cache-Control"])
            Response(Status.Ok, ["Cache-Control" to "max-age=3600"], Content("""{"keys":[]}"""))
        }.with(cache())
        val keys = Jwks(client, conditional = false)
        repeat(2) { keys.readOrThrow() }
        assertEquals(2, calls)
    }
}
