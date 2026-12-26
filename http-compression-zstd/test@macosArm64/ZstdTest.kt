@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package http

import com.ensody.kompressor.internal.zstd.ZSTD_decompress
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString

class ZstdTest {
    @Test
    fun `native zstd frames cover full buffers and empty responses within the HTTP window`() = runTest {
        val bytes = Random(42).nextBytes(300000)
        val coding = zstd()
        val encoded = Content(coding.encode(flowOf(ByteString(bytes), ByteString())))
        repeat(2) { assertContentEquals(bytes, encoded.decoded(bytes.size)) }
        assertContentEquals(byteArrayOf(), Content(coding.encode(emptyFlow())).decoded(0))
        val first = coding.encode(flow {
            emit(ByteString(1))
            error("The encoder waited for another chunk")
        }).first()
        // RFC 8878, 3.1.1.1.2. A descriptor of 0x68 means 8 MiB.
        assertEquals(0, first[4].toInt() and 0x20)
        assertTrue((first[5].toInt() and 255) <= 0x68)
    }

    private suspend fun Content.decoded(size: Int): ByteArray {
        val data = toByteString().toByteArray()
        val output = ByteArray(size + 1)
        data.usePinned { input ->
            output.usePinned { decoded ->
                val count = ZSTD_decompress(
                    decoded.addressOf(0), output.size.toULong(), input.addressOf(0), data.size.toULong(),
                )
                assertEquals(size.toULong(), count)
            }
        }
        return output.copyOf(size)
    }
}
