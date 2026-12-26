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

    @Test
    fun `precompressed files negotiate existing siblings and validate each representation`() = runTest {
        val assets = mapOf(
            ["site.css"] to "original".encodeToByteString(),
            ["site.css.br"] to "brotli".encodeToByteString(),
            ["site.css.gz"] to "gzip".encodeToByteString(),
        )
        val fallback: HttpHandler = { Response(Status.Accepted) }
        val app = fallback.with(staticFiles(["assets"], assets, Precompressed("v2")))
        val get = Request(Method.GET, ["assets", "site.css"])
        val br = get.copy(headers = ["Accept-Encoding" to "zstd, br;q=0.8, gzip;q=0.2"])
        val response = app(br)
        assertEquals("br", response.headers["Content-Encoding"])
        assertEquals("text/css", response.headers["Content-Type"])
        assertEquals("Accept-Encoding", response.headers["Vary"])
        assertEquals("brotli", response.body.decodeToString())
        assertEquals(response.headers, app(br.copy(method = Method.HEAD)).headers)
        val tag = response.headers["ETag"]!!
        val cached = app(br.copy(headers = br.headers + ("If-None-Match" to "W/$tag")))
        assertEquals(Status.NotModified, cached.status)
        assertEquals(Content.Empty, cached.body)
        assertEquals(tag, cached.headers["ETag"])
        val plain = app(get.copy(headers = ["If-None-Match" to tag]))
        assertEquals("original", plain.body.decodeToString())
        assertEquals("Accept-Encoding", plain.headers["Vary"])
        val gzip = app(get.copy(headers = ["Accept-Encoding" to "br;q=0, *", "If-None-Match" to tag]))
        assertEquals("gzip", gzip.headers["Content-Encoding"])
        assertEquals("gzip", gzip.body.decodeToString())
        assertEquals(Status.NotAcceptable, app(get.copy(headers = ["Accept-Encoding" to "zstd, *;q=0"])).status)
        assertEquals("original", fallback.with(staticFiles(["assets"], assets))(br).body.decodeToString())
    }
}
