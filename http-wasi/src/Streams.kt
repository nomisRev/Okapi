package http.wasi

import bindings.Streams
import bindings.Types
import bindings.runtime.ComponentException
import http.*
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.ByteStringBuilder
import wasi.awaitReady

// Only Closed means EOF. An empty nonblocking read means we have to wait.
internal fun Streams.InputStream.readNow(count: Int): List<UByte>? =
    read(count.toULong()).getOrElse { e ->
        if ((e as? ComponentException)?.value == Streams.StreamError.Closed) null else throw e
    }

internal suspend fun Streams.InputStream.next(count: Int): List<UByte>? {
    while (true) {
        val chunk = readNow(count) ?: return null
        if (chunk.isNotEmpty()) return chunk
        subscribe().awaitReady()
    }
}

internal suspend fun Streams.InputStream.readBounded(limit: Int): Content? {
    val bytes = ByteStringBuilder()
    while (true) {
        val remaining = limit - bytes.size
        val chunk = next(minOf(16383, remaining) + 1) ?: break
        if (chunk.size > remaining) return null
        bytes.append(ByteArray(chunk.size) { chunk[it].toByte() })
    }
    return if (bytes.size == 0) Content.Empty else Content(bytes.toByteString())
}

internal fun ComponentException.releaseStreamError(): Boolean = when (val error = value) {
    Streams.StreamError.Closed -> true
    is Streams.StreamError.LastOperationFailed -> {
        error.value.close()
        true
    }
    else -> false
}

internal fun Content.sizeOrNull(): Long? = when (this) {
    Content.Empty -> null
    is Content.Bytes -> bytes.size.toLong()
    is Content.Stream -> length
}

internal suspend fun Types.OutgoingBody.send(content: Content, what: String, limit: Int? = null) {
    val length = content.sizeOrNull()
    var sent = 0L
    write().getOrThrow().use { output ->
        output.whileOpen(content is Content.Stream, { sent != length }) {
            content.chunks().collect { chunk ->
                sent += chunk.size
                if (length != null && sent > length) throw LengthMismatch(what, length, sent)
                require(limit == null || sent <= limit) { "WASI $what exceeds $limit bytes" }
                output.send(chunk)
                // A host may close the stream after exactly Content-Length bytes.
                // OutgoingBody.finish commits the final write without another permit.
                if (sent != length) {
                    output.flush().getOrThrow()
                    output.writable()
                }
            }
        }
    }
    if (length != null && sent != length) throw LengthMismatch(what, length, sent)
}

// wasi:io/streams@0.2.9. A write consumes one permit.
private suspend fun Streams.OutputStream.send(bytes: ByteString) {
    var offset = 0
    while (offset < bytes.size) {
        val permit = writable()
        val count = minOf(permit, (bytes.size - offset).toULong(), 16384uL).toInt()
        write(List(count) { bytes[offset + it].toUByte() }).getOrThrow()
        offset += count
    }
}

private suspend fun Streams.OutputStream.writable(): ULong {
    while (true) {
        val capacity = checkWrite().getOrThrow()
        if (capacity > 0uL) return capacity
        subscribe().awaitReady()
    }
}

// A writable pollable is also ready while the producer is idle. Probe on a
// timer so a peer closing can cancel a producer that is not attempting writes.
private suspend fun Streams.OutputStream.whileOpen(
    streamed: Boolean, incomplete: () -> Boolean, block: suspend () -> Unit,
) {
    if (!streamed) return block()
    coroutineScope {
        val closed = launch {
            while (true) {
                delay(50)
                if (incomplete()) checkWrite().getOrThrow()
            }
        }
        try {
            block()
        } finally {
            closed.cancel()
        }
    }
}
