package http

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path as FilePath
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class StaticFilesTest {
    private fun files(test: suspend (FilePath, HttpHandler) -> Unit) = runTest {
        val temp = Files.createTempDirectory("assets")
        try {
            val root = Files.createDirectory(temp.resolve("public"))
            Files.createDirectory(root.resolve("js"))
            Files.writeString(root.resolve("js/app.js"), "x".repeat(150000))
            Files.writeString(temp.resolve("secret"), "secret")
            val app: HttpHandler = { Response(Status.Accepted) }
            test(root, app.with(staticFiles(["assets"], root)))
        } finally {
            Files.walk(temp).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test
    fun `a file streams with its length and other paths stay with the application`() = files { _, app ->
        val request = Request(Method.GET, ["assets", "js", "app.js"])
        val response = app(request)
        assertEquals("text/javascript", response.headers["Content-Type"])
        assertEquals(150000L, assertIs<Content.Stream>(response.body).length)
        assertEquals("x".repeat(150000), response.body.decodeToString())
        assertEquals(150000L, assertIs<Content.Stream>(app(request.copy(method = Method.HEAD)).body).length)
        assertEquals("GET, HEAD", app(request.copy(method = Method.POST)).headers["Allow"])
        assertEquals(Status.Accepted, app(Request(Method.GET, ["assets2"])).status)
        app(request).body.chunks().first()
    }

    @Test
    fun `a KotlinX IO path uses the same secure directory lookup`() = files { root, _ ->
        val handler = staticFiles(["assets"], kotlinx.io.files.Path(root.toString())).invoke { Response(Status.Accepted) }
        val get = Request(Method.GET, ["assets", "js", "app.js"])
        assertEquals("x".repeat(150000), handler(get).body.decodeToString())
        val variants = staticFiles(["assets"], root, Precompressed()).invoke { Response(Status.Accepted) }
        Files.createSymbolicLink(root.resolve("js/app.js.br"), root.parent.resolve("secret"))
        Files.writeString(root.resolve("js/app.js.zst"), "coded")
        val response = variants(get.copy(headers = ["Accept-Encoding" to "br, zstd"]))
        assertEquals("zstd", response.headers["Content-Encoding"])
        assertEquals(5L, assertIs<Content.Stream>(response.body).length)
        assertEquals("coded", response.body.decodeToString())
        Files.createSymbolicLink(root.resolve("outside"), root.parent)
        assertEquals(Status.NotFound, handler(Request(Method.GET, ["assets", "outside", "secret"])).status)
    }

    @Test
    fun `a path cannot leave the directory or follow a replaced link`() = files { root, app ->
        Files.createSymbolicLink(root.resolve("outside"), root.parent)
        Files.createSymbolicLink(root.resolve("link"), root.parent.resolve("secret"))
        for (path in listOf("", "js", "missing", "%2e%2e/secret", "js%2Fapp.js", "%5csecret", "%00", "outside/secret", "link")) {
            assertEquals(Status.NotFound, app(requestOrNull(Method.GET, "/assets/$path")!!).status, path)
        }
        val answer = app(Request(Method.GET, ["assets", "js", "app.js"]))
        val file = root.resolve("js/app.js")
        Files.delete(file)
        Files.createSymbolicLink(file, root.parent.resolve("secret"))
        assertFailsWith<IOException> { answer.body.toByteString() }
    }
}
