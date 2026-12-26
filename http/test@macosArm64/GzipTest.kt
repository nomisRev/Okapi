@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package http

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlinx.cinterop.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import platform.zlib.*

class GzipTest {
    @Test
    fun `zlib reads gzip framing across full buffers and empty responses`() = runTest {
        val bytes = Random(42).nextBytes(300000)
        val coding = gzip()
        val encoded = Content(coding.encode(flowOf(ByteString(bytes), ByteString())))
        repeat(2) { assertContentEquals(bytes, encoded.decoded(bytes.size)) }
        assertContentEquals(byteArrayOf(), Content(coding.encode(emptyFlow())).decoded(0))
    }

    private suspend fun Content.decoded(size: Int): ByteArray {
        val data = toByteString().toByteArray()
        val output = ByteArray(size + 1)
        memScoped {
            val stream = alloc<z_stream> {
                zalloc = null
                zfree = null
                opaque = null
            }
            assertEquals(Z_OK, inflateInit2(stream.ptr, 15 + 16))
            try {
                data.usePinned { input ->
                    output.usePinned { decoded ->
                        stream.next_in = input.addressOf(0).reinterpret()
                        stream.avail_in = data.size.toUInt()
                        stream.next_out = decoded.addressOf(0).reinterpret()
                        stream.avail_out = output.size.toUInt()
                        assertEquals(Z_STREAM_END, inflate(stream.ptr, Z_FINISH))
                        assertEquals(size.toULong(), stream.total_out)
                    }
                }
            } finally {
                inflateEnd(stream.ptr)
            }
        }
        return output.copyOf(size)
    }
}
