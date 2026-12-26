package http

import io.github.yuroyami.archivekodec.ArchiveKodec
import kotlinx.io.Buffer
import kotlinx.io.readByteString

// RFC 9110, 8.4.1.3. Keep one gzip member for the response. A flush makes
// each slice readable without waiting for the producer to finish.
actual fun gzip(): ContentCoding = chunkCoding("gzip") { slices ->
    val buffer = Buffer()
    val encoder = ArchiveKodec.gzip.encoder { bytes, offset, length ->
        buffer.write(bytes, offset, offset + length)
    }
    slices.collect {
        encoder.write(it)
        encoder.flush()
        if (!buffer.exhausted()) emit(buffer.readByteString())
    }
    encoder.finish()
    if (!buffer.exhausted()) emit(buffer.readByteString())
}
