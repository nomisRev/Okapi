package http.netty

import arrow.fx.coroutines.resourceScope
import http.Endpoint
import http.Method
import http.ServerSentEvent
import http.compression
import http.gzip
import http.invoke
import http.json
import http.ok
import http.routes
import http.server
import http.serverSentEvents
import http.staticFiles
import http.with
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse.BodyHandlers
import java.nio.file.Files
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class PublicFilesTest {
    @Test
    fun `a server compresses the asset and leaves the event stream alone`() = runBlocking(Dispatchers.IO) {
        val root = Files.createTempDirectory("site")
        val file = root.resolve("site.css")
        try {
            val css = "p { color: blue }\n".repeat(8192)
            Files.writeString(file, css)
            resourceScope {
                val feed = Endpoint(Method.GET, "feed", ok(json.serverSentEvents<Int>()))
                val app = routes(feed.server { flowOf(ServerSentEvent(1, "tick", "7")) })
                val handler = app.with(compression(gzip()), staticFiles(["assets"], root))
                val server = nettyServer(handler, host = "127.0.0.1")
                HttpClient.newHttpClient().use { client ->
                    fun request(path: String) = HttpRequest.newBuilder(URI("http://127.0.0.1:${server.port.number}/$path"))
                    fun get(path: String) = client.send(request(path).header("Accept-Encoding", "gzip").build(), BodyHandlers.ofByteArray())
                    val compressed = get("assets/site.css")
                    assertEquals("gzip", compressed.headers().firstValue("Content-Encoding").orElse(null))
                    assertEquals(css, GZIPInputStream(compressed.body().inputStream()).use { it.readBytes().decodeToString() })
                    val head = client.send(request("assets/site.css").HEAD().build(), BodyHandlers.ofByteArray())
                    assertEquals(css.length.toString(), head.headers().firstValue("Content-Length").orElse(null))
                    assertEquals(0, head.body().size)
                    val events = get("feed")
                    assertEquals(null, events.headers().firstValue("Content-Encoding").orElse(null))
                    assertEquals("event: tick\nid: 7\ndata: 1\n\n", events.body().decodeToString())
                }
            }
        } finally {
            Files.deleteIfExists(file)
            Files.delete(root)
        }
    }
}
