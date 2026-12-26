package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.io.files.Path as FilePath

class DirectoryTest {
    @Test
    fun `a file under a preopened directory is served`() = runTest {
        val app = staticFiles(["public"], FilePath("/public")).invoke { Response(Status.Accepted) }
        val get = Request(Method.GET, ["public", "welcome.txt"])
        assertEquals("hello", app(get).body.decodeToString())
        assertEquals(Status.NotFound, app(Request(Method.GET, ["public", "missing"])).status)
    }
}
