package http.cache

import http.*
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.ByteStringBuilder
import kotlinx.io.bytestring.append

// The exchange owns collection. An early stop, cancellation or upstream failure skips publication.
internal suspend fun Response.record(
    limit: Int, save: suspend (Content) -> Unit, skip: suspend () -> Unit,
): Response {
    when (val source = body) {
        Content.Empty -> save(Content.Empty)
        is Content.Bytes -> if (source.bytes.size <= limit) save(source) else skip()
        is Content.Stream -> {
            val length = source.length
            if (length != null && length > limit) skip()
            else return copy(body = Content.Stream(length, flow {
                var buffer: ByteStringBuilder? = ByteStringBuilder()
                source.chunks.collect { chunk ->
                    buffer?.let {
                        if (chunk.size <= limit - it.size) it.append(chunk) else buffer = null
                    }
                    emit(chunk)
                }
                val all = buffer
                if (all != null && (length == null || all.size.toLong() == length)) save(Content(all.toByteString()))
                else skip()
            }))
        }
    }
    return this
}
