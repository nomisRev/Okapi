package http

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.ByteString

/** RFC 9110, 8.4.1.3. Flush each chunk so the peer can read it before the next one arrives. */
fun gzip(): ContentCoding = streamCoding("gzip") { GZIPOutputStream(it, true) }

/**
 * A JVM coding that writes to an [OutputStream]. Each collection creates its own
 * encoder. It must flush pending bytes on flush and finish the stream on close.
 * Cancellation closes the encoder too, dropping any final bytes.
 */
fun streamCoding(name: String, encoder: (OutputStream) -> OutputStream): ContentCoding = ContentCoding(name) { chunks ->
    flow {
        val buffer = ByteArrayOutputStream()
        encoder(buffer).use { output ->
            chunks.collect { chunk ->
                // Keep temporary storage bounded even for one large Content.Bytes.
                var offset = 0
                while (offset < chunk.size) {
                    val end = offset + minOf(128 * 1024, chunk.size - offset)
                    output.write(chunk.toByteArray(offset, end))
                    output.flush()
                    if (buffer.size() > 0) emit(ByteString(buffer.toByteArray()))
                    buffer.reset()
                    offset = end
                }
            }
        }
        if (buffer.size() > 0) emit(ByteString(buffer.toByteArray()))
    }
}
