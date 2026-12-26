package http

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.ByteString

/**
 * A response coding that consumes bounded nonempty slices. Allocate the encoder in
 * [encode], finish after the input completes and release it even on cancellation.
 */
fun chunkCoding(
    name: String,
    encode: suspend FlowCollector<ByteString>.(Flow<ByteArray>) -> Unit,
): ContentCoding = ContentCoding(name) { chunks ->
    flow {
        encode(flow {
            chunks.collect { chunk ->
                var offset = 0
                while (offset < chunk.size) {
                    val end = offset + minOf(128 * 1024, chunk.size - offset)
                    emit(chunk.toByteArray(offset, end))
                    offset = end
                }
            }
        })
    }
}
