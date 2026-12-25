package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path as FilePath
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.writeString

class DirectoryTest {
    @Test
    fun `serve a directory from a KotlinX IO path on macOS`() = runTest {
        val root = FilePath(SystemTemporaryDirectory, Uuid.random().toString())
        val file = FilePath(root, "welcome.txt")
        SystemFileSystem.createDirectories(root)
        try {
            val text = "héllo".repeat(30000)
            SystemFileSystem.sink(file).buffered().use { it.writeString(text) }
            val app = staticFiles(["public"], root).invoke { Response(Status.Accepted) }
            val get = Request(Method.GET, ["public", "welcome.txt"])
            assertEquals(180000L, assertIs<Content.Stream>(app(get.copy(method = Method.HEAD)).body).length)
            app(get).body.chunks().first()
            assertEquals(text, app(get).body.decodeToString())
            assertEquals(Status.NotFound, app(Request(Method.GET, ["public", "missing"])).status)
        } finally {
            SystemFileSystem.delete(file, mustExist = false)
            SystemFileSystem.delete(root)
        }
    }
}
