package http

import kotlinx.io.bytestring.*

// Minimal framing for the API trial, not a general MIME implementation. RFC 2046, 5.1.1.
internal sealed interface Frame
internal class Start(val name: String, val filename: String?, val type: MediaType?) : Frame
internal class Data(val bytes: ByteString) : Frame
internal object End : Frame

private fun start(text: String): Start {
    val lines = text.split("\r\n")
    fun header(name: String) = lines.firstOrNull { it.startsWith("$name:", true) }?.substringAfter(':')?.trim()
    val disposition = requireNotNull(header("Content-Disposition"))
    require(disposition.substringBefore(';').equals("form-data", true))
    fun param(key: String) = Regex(""";\s*$key="([^"]*)"""", RegexOption.IGNORE_CASE).find(disposition)?.groupValues?.get(1)
    return Start(requireNotNull(param("name")), param("filename"), header("Content-Type")?.let { MediaType(it) })
}

private fun ByteString.findBytes(marker: ByteString): Int {
    outer@ for (i in 0..size - marker.size) {
        for (j in 0 until marker.size) if (this[i + j] != marker[j]) continue@outer
        return i
    }
    return -1
}

internal class Decoder(boundary: String) {
    private val marker = "\r\n--$boundary".encodeToByteString()
    private val split = "\r\n\r\n".encodeToByteString()
    private var pending = "\r\n".encodeToByteString()
    private enum class State { First, Headers, Body, Done }
    private var state = State.First

    fun finish() = require(state == State.Done) { "missing closing boundary" }

    // Retain a possible delimiter prefix when a network chunk ends inside it.
    fun feed(chunk: ByteString): List<Frame> = buildList {
        if (state == State.Done) return@buildList
        pending = ByteStringBuilder().apply { append(pending); append(chunk) }.toByteString()
        while (true) {
            when (state) {
                State.First, State.Body -> {
                    val index = pending.findBytes(marker)
                    if (index < 0 || pending.size < index + marker.size + 2) {
                        val keep = (pending.size - marker.size - 1).coerceAtLeast(0)
                        if (keep > 0) {
                            if (state == State.Body) add(Data(pending.substring(0, keep)))
                            pending = pending.substring(keep)
                        }
                        return@buildList
                    }
                    val end = index + marker.size
                    val suffix = pending.substring(end, end + 2).decodeToString()
                    if (suffix != "--" && suffix != "\r\n") {
                        if (state == State.Body) add(Data(pending.substring(0, index + 1)))
                        pending = pending.substring(index + 1)
                        continue
                    }
                    if (state == State.Body) {
                        if (index > 0) add(Data(pending.substring(0, index)))
                        add(End)
                    }
                    pending = pending.substring(end + 2)
                    state = if (suffix == "--") State.Done else State.Headers
                }
                State.Headers -> {
                    val index = pending.findBytes(split)
                    if (index < 0) return@buildList
                    add(start(pending.substring(0, index).decodeToString()))
                    pending = pending.substring(index + split.size)
                    state = State.Body
                }
                State.Done -> return@buildList
            }
        }
    }
}
