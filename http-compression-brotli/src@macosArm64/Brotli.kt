@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package http

import com.ensody.kompressor.internal.brotli.*
import kotlinx.cinterop.*
import kotlinx.io.bytestring.ByteString

actual fun brotli(quality: Int): ContentCoding {
    require(quality in -1..11)
    return chunkCoding("br") { chunks ->
        val state = checkNotNull(BrotliEncoderCreateInstance(null, null, null))
        try {
            if (quality >= 0) check(BrotliEncoderSetParameter(state, BROTLI_PARAM_QUALITY, quality.toUInt()) == BROTLI_TRUE)
            val buffer = ByteArray(128 * 1024)
            suspend fun write(bytes: ByteArray?) = memScoped {
                val input = alloc<CPointerVar<UByteVar>>()
                val output = alloc<CPointerVar<UByteVar>>()
                val unread = alloc<ULongVar> { value = bytes?.size?.toULong() ?: 0uL }
                val space = alloc<ULongVar>()
                val operation = if (bytes == null) BROTLI_OPERATION_FINISH else BROTLI_OPERATION_FLUSH
                fun compress() {
                    check(BrotliEncoderCompressStream(
                        state, operation, unread.ptr, input.ptr, space.ptr, output.ptr, null,
                    ) == BROTLI_TRUE) { "Brotli compression failed" }
                }
                do {
                    buffer.usePinned { destination ->
                        output.value = destination.addressOf(0).reinterpret()
                        space.value = buffer.size.toULong()
                        if (unread.value == 0uL) {
                            input.value = null
                            compress()
                        } else checkNotNull(bytes).usePinned { source ->
                            input.value = source.addressOf(bytes.size - unread.value.toInt()).reinterpret()
                            compress()
                        }
                    }
                    val count = buffer.size - space.value.toInt()
                    if (count > 0) emit(ByteString(buffer, 0, count))
                } while (unread.value > 0uL || BrotliEncoderHasMoreOutput(state) == BROTLI_TRUE)
                if (bytes == null) check(BrotliEncoderIsFinished(state) == BROTLI_TRUE)
            }
            chunks.collect { write(it) }
            write(null)
        } finally {
            BrotliEncoderDestroyInstance(state)
        }
    }
}
