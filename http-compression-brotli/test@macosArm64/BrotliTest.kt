@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package http

import com.ensody.kompressor.internal.brotli.BROTLI_DECODER_RESULT_SUCCESS
import com.ensody.kompressor.internal.brotli.BrotliDecoderDecompress
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.cinterop.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString

class BrotliTest {
    @Test
    fun `native Brotli flushes and completes full buffers and empty responses`() = runTest {
        val bytes = Random(42).nextBytes(300000)
        val coding = brotli()
        val encoded = Content(coding.encode(flowOf(ByteString(bytes), ByteString())))
        repeat(2) { assertContentEquals(bytes, encoded.decoded(bytes.size)) }
        assertContentEquals(byteArrayOf(), Content(coding.encode(emptyFlow())).decoded(0))
        val first = coding.encode(flow {
            emit(ByteString(1))
            error("The encoder waited for another chunk")
        }).first()
        assertTrue(first.size > 0)
        assertFailsWith<IllegalArgumentException> { brotli(12) }
    }

    private suspend fun Content.decoded(size: Int): ByteArray {
        val data = toByteString().toByteArray()
        val output = ByteArray(size + 1)
        memScoped {
            val count = alloc<ULongVar> { value = output.size.toULong() }
            data.usePinned { input ->
                output.usePinned { decoded ->
                    val result = BrotliDecoderDecompress(
                        data.size.toULong(), input.addressOf(0).reinterpret(), count.ptr, decoded.addressOf(0).reinterpret(),
                    )
                    assertEquals(BROTLI_DECODER_RESULT_SUCCESS, result)
                    assertEquals(size.toULong(), count.value)
                }
            }
        }
        return output.copyOf(size)
    }
}
