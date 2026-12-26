package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import org.brotli.dec.BrotliInputStream

class BrotliTest {
    private suspend fun Content.decoded(): String =
        BrotliInputStream(toByteString().toByteArray().inputStream()).use { it.readBytes().decodeToString() }

    @Test
    fun `a pure Java decoder reads br negotiated ahead of gzip`() = runTest {
        val text = "héllo world".repeat(30000)
        val server: HttpHandler = { Response(Status.Ok, ["Content-Type" to "text/plain"], Content(text)) }
        val app = server.with(compression(brotli(), gzip()))
        val answer = app(Request(Method.GET, [], headers = ["Accept-Encoding" to "gzip;q=0.4, br"]))
        assertEquals("br", answer.headers["Content-Encoding"])
        assertEquals(text, answer.body.decoded())
    }

    @Test
    fun `a new encoder per collection handles empty streams and empty chunks`() = runTest {
        val coding = brotli(quality = 1)
        val body = Content(coding.encode(flowOf("a".encodeToByteString(), ByteString(), "b".encodeToByteString())))
        repeat(2) { assertEquals("ab", body.decoded()) }
        assertEquals("", Content(coding.encode(emptyFlow())).decoded())
    }

    @Test
    fun `a reader can stop before the producer finishes`() = runTest {
        val input = flow {
            emit("first".encodeToByteString())
            error("The encoder waited for another chunk")
        }
        assertTrue(brotli().encode(input).first().size > 0)
    }

    @Test
    fun `an invalid quality fails at configuration`() {
        assertFailsWith<IllegalArgumentException> { brotli(12) }
    }
}
