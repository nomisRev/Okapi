package http

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.zip.GZIPOutputStream
import kotlinx.io.bytestring.ByteString

/** RFC 9110, 8.4.1.3. Flush each chunk so the peer can read it before the next one arrives. */
actual fun gzip(): ContentCoding = streamCoding("gzip") { GZIPOutputStream(it, true) }

/**
 * A JVM coding that writes to an [OutputStream]. Each collection creates its own
 * encoder. It must flush pending bytes on flush and finish the stream on close.
 * Cancellation closes the encoder too, dropping any final bytes.
 */
fun streamCoding(name: String, encoder: (OutputStream) -> OutputStream): ContentCoding = chunkCoding(name) { slices ->
    val buffer = ByteArrayOutputStream()
    encoder(buffer).use { output ->
        slices.collect { bytes ->
            output.write(bytes)
            output.flush()
            if (buffer.size() > 0) emit(ByteString(buffer.toByteArray()))
            buffer.reset()
        }
    }
    if (buffer.size() > 0) emit(ByteString(buffer.toByteArray()))
}
