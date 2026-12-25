package http

import java.util.zip.GZIPInputStream
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.Test
import kotlin.test.assertEquals

class GzipTest {
    @Test
    fun `inflate a complete response and a streamed response with the JDK`() = runTest {
        val text = "héllo".repeat(4096)
        for (body in listOf(Content(text), Content(flowOf(text.take(5).encodeToByteString(), text.drop(5).encodeToByteString())))) {
            val headers: Headers = ["Content-Type" to "text/plain", "ETag" to "\"original\"", "Content-Length" to "24576"]
            val server: HttpHandler = { Response(Status.Ok, headers, body) }
            val answer = server.with(compression(gzip()))(Request(Method.GET, [], headers = ["Accept-Encoding" to "gzip"]))
            assertEquals("gzip", answer.headers["Content-Encoding"])
            assertEquals(null, answer.headers["ETag"])
            assertEquals(null, answer.headers["Content-Length"])
            val bytes = answer.body.toByteString().toByteArray()
            assertEquals(text, GZIPInputStream(bytes.inputStream()).use { it.readBytes().decodeToString() })
        }
    }
}
