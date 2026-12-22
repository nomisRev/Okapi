package http

import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import kotlin.uuid.Uuid

internal sealed interface Frame
internal class Start(val name: String, val filename: String?, val type: MediaType?) : Frame
internal class Data(val bytes: ByteString) : Frame
internal object End : Frame

private const val CR = '\r'.code.toByte()
private const val LF = '\n'.code.toByte()
private const val DASH = '-'.code.toByte()

internal fun badMultipart(reason: String, status: Status = Status.BadRequest): Nothing =
    throw Rejected(listOf(Problem(In.Body, "body", false, reason, status)))

// RFC 7578, 4.1 and RFC 2046, 5.1.1. The value is case-sensitive even when quoted.
internal fun multipartBoundary(type: MediaType?): String {
    if (type == null || !MediaType.Multipart.FormData.accepts(type)) {
        badMultipart("expected multipart/form-data", Status.UnsupportedMediaType)
    }
    val boundary = type.parameter("boundary") ?: badMultipart("missing multipart boundary")
    fun valid(c: Char) = c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z' || c in "'()+_,-./:=? "
    if (boundary.length !in 1..70 || boundary.last() == ' ' || !boundary.all(::valid)) {
        badMultipart("invalid multipart boundary")
    }
    return boundary
}

// Use a fresh delimiter for each write. A streamed file cannot be scanned ahead for a collision.
internal fun newBoundary(): String = Uuid.random().toString()

internal fun multipartClose(boundary: String): ByteString = "--$boundary--\r\n".encodeToByteString()

/**
 * RFC 2046, 5.1.1. Only a possible delimiter or the headers of one part outlive a chunk.
 * The CRLF before a delimiter belongs to it. A mismatch returns all those bytes to the file.
 */
internal class MultipartDecoder(boundary: String, private val limits: MultipartLimits) {
    internal enum class State { Preamble, Headers, Body, Done }
    internal enum class Match { Partial, Miss, Complete }

    private val marker = "\r\n--$boundary".encodeToByteArray()
    // Headers and padded delimiters use this space at different times. A small header limit
    // must still allow a complete delimiter, and a high limit need not be allocated up front.
    private var pending = ByteArray(1024)
    private var state = State.Preamble
    private var count = 0L
    // At the start of the message the CRLF is implicit.
    private var used = 2

    private fun append(byte: Byte) {
        if (used == pending.size) pending = pending.copyOf(minOf(used * 2L, Int.MAX_VALUE.toLong()).toInt())
        pending[used++] = byte
    }

    // Let the reader consume each section before looking at later headers in the same chunk.
    internal inline fun feed(chunk: ByteString, emit: (Frame) -> Unit) {
        var from = 0
        var carried = if (state == State.Body) used else 0
        for (i in 0 until chunk.size) {
            val byte = chunk[i]
            when (state) {
                State.Done -> return // epilogue
                State.Headers -> {
                    if (used == limits.maxHeaderBytes) limits.headersTooLarge()
                    append(byte)
                    if (used >= 4 && byte == LF && pending[used - 2] == CR && pending[used - 3] == LF && pending[used - 4] == CR) {
                        emit(multipartStart(pending, used - 4))
                        state = State.Body
                        used = 0
                        from = i + 1
                    }
                }
                State.Preamble, State.Body -> {
                    if (used == 0 && byte != CR) continue
                    when (match(byte)) {
                        Match.Partial -> continue
                        Match.Miss -> {
                            // The rest of the failed match is still in chunk[from..i].
                            if (carried > 0) emit(Data(ByteString(pending, 0, carried)))
                            carried = 0
                            // No other byte in the marker can start another match.
                            used = if (byte == CR) 1 else 0
                            pending[0] = CR
                        }
                        Match.Complete -> {
                            if (state == State.Body) {
                                val until = i + 1 - used
                                if (until > from) emit(Data(chunk.substring(from, until)))
                                emit(End)
                            }
                            carried = 0
                            if (closing()) state = State.Done
                            else {
                                limits.checkCount(++count)
                                state = State.Headers
                            }
                            used = 0
                        }
                    }
                }
            }
        }
        if (state == State.Body && chunk.size - used > from) {
            emit(Data(if (from == 0 && used == 0) chunk else chunk.substring(from, chunk.size - used)))
        }
    }

    private fun closing(): Boolean = used >= marker.size + 2 && pending[marker.size] == DASH

    private fun match(byte: Byte): Match {
        val index = used
        append(byte)
        if (index < marker.size) return if (byte == marker[index]) Match.Partial else Match.Miss
        if (index == marker.size && byte == DASH) return Match.Partial
        if (index == marker.size + 1 && pending[marker.size] == DASH) {
            return if (byte == DASH) Match.Partial else Match.Miss
        }
        if (pending[index - 1] == CR) return if (byte == LF) Match.Complete else Match.Miss
        if (byte == CR) return Match.Partial
        if (byte != ' '.code.toByte() && byte != '\t'.code.toByte()) return Match.Miss
        val padding = used - marker.size - if (closing()) 2 else 0
        if (padding > limits.maxPaddingBytes) {
            badMultipart("multipart delimiter padding exceeds ${limits.maxPaddingBytes} bytes", Status.ContentTooLarge)
        }
        return Match.Partial
    }

    // A closing delimiter need not have a final CRLF. Wait for EOF before deciding whether
    // "--boundary--" at the end of a chunk closes the body or is part of "--boundary--more".
    fun finish(): List<Frame> {
        if (state == State.Done) return emptyList()
        if (state == State.Headers || !closing() || pending[used - 1] == CR) badMultipart("missing closing multipart boundary")
        val end = state == State.Body
        state = State.Done
        return if (end) listOf(End) else emptyList()
    }
}
