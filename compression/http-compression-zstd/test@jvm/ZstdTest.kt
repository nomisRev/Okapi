package http

import io.airlift.compress.zstd.ZstdInputStream
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ZstdTest {
    private fun decode(bytes: ByteArray): ByteArray = ZstdInputStream(bytes.inputStream()).use { it.readBytes() }

    @Test
    fun `an independent decoder reads a negotiated response larger than the HTTP window`() = runTest {
        val text = "héllo".repeat(1500000)
        val server: HttpHandler = { Response(Status.Ok, ["Content-Type" to "text/plain"], Content(text)) }
        val app = server.with(compression(zstd(), gzip()))
        val answer = app(Request(Method.GET, [], headers = ["Accept-Encoding" to "gzip;q=0.3, zstd"]))
        assertEquals("zstd", answer.headers["Content-Encoding"])
        val bytes = answer.body.toByteString().toByteArray()
        // RFC 8878, 3.1.1.1.2. For a multi-segment frame the descriptor 0x68 means 8 MiB.
        assertEquals(0, bytes[4].toInt() and 0x20)
        assertTrue((bytes[5].toInt() and 255) <= 0x68)
        assertContentEquals(text.encodeToByteArray(), decode(bytes))
    }

    @Test
    fun `an empty stream and repeated collections produce complete frames`() = runTest {
        val coding = zstd()
        val empty = Content(coding.encode(emptyFlow())).toByteString().toByteArray()
        assertTrue(empty.isNotEmpty())
        assertContentEquals(byteArrayOf(), decode(empty))
        val encoded = coding.encode(flowOf("one".encodeToByteString(), ByteString(), "two".encodeToByteString()))
        repeat(2) {
            assertEquals("onetwo", decode(Content(encoded).toByteString().toByteArray()).decodeToString())
        }
    }

    @Test
    fun `the first compressed bytes arrive before the next chunk is requested`() = runTest {
        var stopped = false
        val chunks = flow {
            try {
                emit("one".encodeToByteString())
                error("The caller took only the first chunk")
            } finally {
                stopped = true
            }
        }
        assertTrue(zstd().encode(chunks).first().size > 0)
        assertTrue(stopped)
    }
}
