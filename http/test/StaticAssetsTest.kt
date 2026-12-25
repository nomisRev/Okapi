package http

import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.Test
import kotlin.test.assertEquals

class StaticAssetsTest {
    @Test
    fun `embedded public files work without a filesystem`() = runTest {
        val assets = mapOf(["ui", "site.css"] to "p {}".encodeToByteString())
        val fallback: HttpHandler = { Response(Status.Accepted) }
        val app = fallback.with(staticFiles(["assets"], assets))
        val get = Request(Method.GET, ["assets", "ui", "site.css"])
        val response = app(get)
        assertEquals("text/css", response.headers["Content-Type"])
        assertEquals("p {}", response.body.decodeToString())
        assertEquals(Status.Ok, app(get.copy(method = Method.HEAD)).status)
        assertEquals("GET, HEAD", app(get.copy(method = Method.POST)).headers["Allow"])
        assertEquals(Status.Accepted, app(Request(Method.GET, ["assets2"])).status)
        for (path in listOf("", "ui", "../site.css", "ui%2Fsite.css", "%00", "missing"))
            assertEquals(Status.NotFound, app(requestOrNull(Method.GET, "/assets/$path")!!).status)
    }
}
