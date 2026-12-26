package http

import com.aayushatharva.brotli4j.Brotli4jLoader
import com.aayushatharva.brotli4j.encoder.BrotliOutputStream
import com.aayushatharva.brotli4j.encoder.Encoder

/**
 * Brotli for [compression] on the JVM. The `br` coding carries a Brotli stream (RFC 7932, 9).
 * [quality] is 0 through 11, or -1 for Brotli's own default. Load the native library
 * when the middleware is configured, before a response head can go out.
 */
actual fun brotli(quality: Int): ContentCoding {
    val parameters = Encoder.Parameters.create(quality)
    Brotli4jLoader.ensureAvailability()
    return streamCoding("br") { output -> BrotliOutputStream(output, parameters) }
}
