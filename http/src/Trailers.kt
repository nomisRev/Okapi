package http

/**
 * Fields sent after the body (RFC 9110, 6.5). Names are known before sending; values are produced after the body succeeds.
 * `trailers = ["Content-Digest" to { checksum() }]`. Producers run sequentially, once per transmission, in field order.
 * A field's definition must permit its use in trailers. Initial headers and trailers remain separate.
 */
class Trailers private constructor(
    /** Names to announce in `Trailer` (RFC 9110, 6.6.2). Received fields may include names not announced here. */
    val names: List<String>,
    private val read: suspend () -> Headers,
) {
    /**
     * The trailing fields. Does not consume the body: consume it first, or concurrently with this wait.
     * A client's received fields are stable across reads. An outgoing value invokes its producers each time.
     */
    suspend fun await(): Headers = read()

    internal suspend fun whole(): Trailers {
        if (this === Empty || this === Unavailable) return this
        val fields = await()
        if (fields.isEmpty()) return Empty
        return received((0 until fields.size).map(fields::name)) { fields }
    }

    companion {
        val Empty: Trailers = Trailers([]) { Headers.Empty }

        /** The engine cannot expose trailers. Reading fails; forwarding sends no trailing fields. */
        val Unavailable: Trailers = Trailers([]) {
            throw UnsupportedOperationException("This engine cannot expose response trailers")
        }

        operator fun of(vararg fields: Pair<String, suspend () -> String>): Trailers =
            if (fields.isEmpty()) Empty else Trailers(fields.map { it.first }) {
                val headers = Headers.Builder(fields.size)
                for ([name, value] in fields) headers.add(name, value())
                headers.build()
            }

        /** For engines: [read] returns the complete received fields, including any unannounced names. */
        fun received(names: List<String> = [], read: suspend () -> Headers): Trailers = Trailers(names, read)
    }
}
