package tickets

import http.*
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class AssetsTest {
    @Test
    fun `single assets accept both inferred and explicit media types`() = runBlocking {
        val custom = MediaType("text/vnd.night-tide")
        val serve = routes(asset("show.md", "# Show"), asset("index.md", "Index", custom))
        assertEquals("text/markdown", serve(Request(Method.GET, ["show.md"])).headers["Content-Type"])
        assertEquals(custom.text, serve(Request(Method.GET, ["index.md"])).headers["Content-Type"])
        assertEquals(MediaType.Application.OctetStream, fileType("unknown.no-such-format"))
        assertEquals(MediaType.Application.OctetStream, fileType("README"))
        assertEquals(MediaType("application/manifest+json"), fileType("show.webmanifest"))
        assertEquals(MediaType("image/avif"), fileType("photo.AVIF"))
        assertEquals(MediaType("audio/mpeg"), fileType("intro.mp3"))
        assertEquals(MediaType("video/mp4"), fileType("intro.mp4"))
        assertEquals(MediaType("application/wasm"), fileType("show.wasm"))
    }

    @Test
    fun `a directory owns its prefix and can override one extension`() = runBlocking {
        val root = Files.createTempDirectory("night-tide-public")
        try {
            val fonts = Files.createDirectory(root.resolve("fonts"))
            Files.writeString(fonts.resolve("show.WOFF2"), "test font")
            Files.writeString(root.resolve("seats.plan"), "plan")
            val mount = staticFiles(["assets"], root) { name ->
                if (name.endsWith(".plan")) MediaType("application/vnd.night-tide") else fileType(name)
            }
            val handler = mount { Response(Status.NoContent) }
            val font = handler(Request(Method.GET, ["assets", "fonts", "show.WOFF2"]))
            assertEquals(Status.Ok, font.status)
            assertEquals("font/woff2", font.headers["Content-Type"])
            assertEquals("nosniff", font.headers["X-Content-Type-Options"])
            val plan = handler(Request(Method.HEAD, ["assets", "seats.plan"]))
            assertEquals("application/vnd.night-tide", plan.headers["Content-Type"])
            assertEquals(Status.NotFound, handler(Request(Method.GET, ["assets", "unknown"])).status)
            assertEquals(Status.NoContent, handler(Request(Method.GET, ["elsewhere"])).status)
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
