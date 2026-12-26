@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package http

import com.ensody.kompressor.internal.zstd.*
import kotlinx.cinterop.*
import kotlinx.io.bytestring.ByteString

actual fun zstd(): ContentCoding = chunkCoding("zstd") { chunks ->
    val context = checkNotNull(ZSTD_createCCtx())
    try {
        // RFC 9659, 3. Bound the frame window to 8 MiB.
        checked(ZSTD_CCtx_setParameter(context, ZSTD_c_windowLog, 23))
        val buffer = ByteArray(128 * 1024)
        suspend fun write(bytes: ByteArray?) = memScoped {
            val input = alloc<ZSTD_inBuffer> {
                pos = 0uL
                size = bytes?.size?.toULong() ?: 0uL
            }
            val output = alloc<ZSTD_outBuffer> { size = buffer.size.toULong() }
            do {
                val remaining = buffer.usePinned { destination ->
                    output.dst = destination.addressOf(0)
                    output.pos = 0uL
                    if (bytes == null) {
                        input.src = null
                        ZSTD_compressStream2(context, output.ptr, input.ptr, ZSTD_e_end)
                    } else bytes.usePinned { source ->
                        input.src = source.addressOf(0)
                        ZSTD_compressStream2(context, output.ptr, input.ptr, ZSTD_e_flush)
                    }
                }
                checked(remaining)
                if (output.pos > 0uL) emit(ByteString(buffer, 0, output.pos.toInt()))
            } while (remaining != 0uL)
        }
        chunks.collect { write(it) }
        write(null)
    } finally {
        ZSTD_freeCCtx(context)
    }
}

private fun checked(result: ULong) {
    check(ZSTD_isError(result) == 0u) { "Zstandard: ${ZSTD_getErrorName(result)?.toKString()}" }
}
