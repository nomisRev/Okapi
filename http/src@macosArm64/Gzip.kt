@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package http

import kotlinx.cinterop.*
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.io.bytestring.ByteString
import platform.zlib.*

actual fun gzip(): ContentCoding = chunkCoding("gzip") { chunks ->
    memScoped {
        val stream = alloc<z_stream> {
            zalloc = null
            zfree = null
            opaque = null
        }
        // RFC 9110, 8.4.1.3. Add 16 to zlib's 15-bit window to write gzip framing.
        check(deflateInit2(stream.ptr, Z_DEFAULT_COMPRESSION, Z_DEFLATED, 15 + 16, 8, Z_DEFAULT_STRATEGY) == Z_OK)
        try {
            val buffer = ByteArray(128 * 1024)
            chunks.collect { deflateSlice(stream, it, buffer, Z_SYNC_FLUSH) }
            deflateSlice(stream, null, buffer, Z_FINISH)
        } finally {
            deflateEnd(stream.ptr)
        }
    }
}

private suspend fun FlowCollector<ByteString>.deflateSlice(
    stream: z_stream, input: ByteArray?, buffer: ByteArray, mode: Int,
) {
    stream.avail_in = input?.size?.toUInt() ?: 0u
    do {
        val result = buffer.usePinned { output ->
            stream.next_out = output.addressOf(0).reinterpret()
            stream.avail_out = buffer.size.toUInt()
            if (stream.avail_in == 0u) {
                stream.next_in = null
                deflate(stream.ptr, mode)
            } else checkNotNull(input).usePinned { source ->
                stream.next_in = source.addressOf(input.size - stream.avail_in.toInt()).reinterpret()
                deflate(stream.ptr, mode)
            }
        }
        check(result == Z_OK || result == Z_STREAM_END) { "zlib deflate failed: $result" }
        val count = buffer.size - stream.avail_out.toInt()
        if (count > 0) emit(ByteString(buffer, 0, count))
    } while (result != Z_STREAM_END && (mode == Z_FINISH || stream.avail_out == 0u))
}
