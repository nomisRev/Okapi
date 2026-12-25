package http

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.ByteString

/** RFC 9110, 8.4.1.3. Flush each chunk so the peer can read it before the next one arrives. */
fun gzip(): ContentCoding = ContentCoding("gzip") { chunks ->
    flow {
        val buffer = ByteArrayOutputStream()
        GZIPOutputStream(buffer, true).use { gzip ->
            chunks.collect { chunk ->
                if (chunk.size > 0) {
                    gzip.write(chunk.toByteArray())
                    gzip.flush()
                    emit(ByteString(buffer.toByteArray()))
                    buffer.reset()
                }
            }
        }
        emit(ByteString(buffer.toByteArray()))
    }
}
