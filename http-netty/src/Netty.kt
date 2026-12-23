package http.netty

import java.util.concurrent.RejectedExecutionException
import http.StreamConsumed
import http.Content
import http.Headers
import io.netty.buffer.ByteBuf
import io.netty.buffer.ByteBufUtil
import io.netty.buffer.Unpooled
import io.netty.handler.codec.http.HttpHeaders
import io.netty.util.concurrent.EventExecutor
import io.netty.util.concurrent.Future
import io.netty.util.concurrent.GenericFutureListener
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.ByteStringBuilder
import kotlinx.io.bytestring.append
import kotlinx.io.bytestring.unsafe.UnsafeByteStringApi
import kotlinx.io.bytestring.unsafe.UnsafeByteStringOperations

// What the server and the client share: how a coroutine waits for Netty, and how bytes cross.

/** A body of which the length is said, and is not more than this, is waited for: the handler gets [Content.Bytes]. */
internal const val WHOLE_AT_MOST = 64L * 1024

/** Waits until Netty is done, and fails with what Netty failed with. `await` is Netty's own name, and it blocks. */
internal suspend fun Future<*>.done() {
    if (!isDone) suspendCancellableCoroutine { continuation ->
        @Suppress("UNCHECKED_CAST")
        (this as Future<Any?>).addListener(GenericFutureListener<Future<Any?>> { continuation.resume(Unit) })
    }
    cause()?.let { throw it }
}

internal inline fun EventExecutor.onLoop(crossinline block: () -> Unit) {
    if (inEventLoop()) return block()
    // A loop that has stopped has closed its channels, and each failed what it had in flight as it closed: what was for
    // one of them has nothing left to do. A sending that outlives its call comes here when its client is closed.
    try {
        execute { block() }
    } catch (_: RejectedExecutionException) {
    }
}

/**
 * The fields as they came, in order. `iteratorCharSequence` hands out Netty's own entries, where `entries()` and `iterator()`
 * make a `Map.Entry` for each field, and a `List` around them. A name that Netty knows is a shared `AsciiString`,
 * which keeps its `String` once it has made it.
 */
internal inline fun HttpHeaders.copied(wanted: (name: String) -> Boolean = { true }): Headers {
    val headers = Headers.Builder(size())
    for (field in iteratorCharSequence()) {
        val name = field.key.toString()
        if (wanted(name)) headers.add(name, field.value.toString())
    }
    return headers.build()
}

/** The bytes are not copied: a [ByteString] does not change, and Netty only reads what it sends. */
@OptIn(UnsafeByteStringApi::class)
internal fun ByteString.asByteBuf(): ByteBuf {
    var buffer: ByteBuf = Unpooled.EMPTY_BUFFER
    UnsafeByteStringOperations.withByteArrayUnsafe(this) { buffer = Unpooled.wrappedBuffer(it) }
    return buffer
}

/** One copy: out of the buffer that Netty takes back. */
@OptIn(UnsafeByteStringApi::class)
internal fun ByteBuf.toByteString(): ByteString =
    if (isReadable) UnsafeByteStringOperations.wrapUnsafe(ByteBufUtil.getBytes(this)) else ByteString()

internal fun whole(chunks: List<ByteString>): Content = when (chunks.size) {
    0 -> Content.Empty
    1 -> Content.Bytes(chunks[0])
    else -> Content.Bytes(joined(chunks))
}

@OptIn(UnsafeByteStringApi::class)
internal fun joined(chunks: List<ByteString>): ByteString {
    if (chunks.size == 1) return chunks[0]
    val all = ByteArray(chunks.sumOf { it.size })
    var at = 0
    for (chunk in chunks) {
        chunk.copyInto(all, at)
        at += chunk.size
    }
    return UnsafeByteStringOperations.wrapUnsafe(all)
}

/**
 * A body as it arrives: the event loop offers the chunks, and one collector takes them.
 * The connection is read only when the collector has nothing left, so a slow collector is a slow sender.
 *
 * @param more called on the event loop when the collector waits for a chunk.
 * @param ended called when the collection ends: `true` when it came to the end of the body.
 */
internal class Inbound(
    private val loop: EventExecutor,
    private val more: () -> Unit,
    private val ended: (complete: Boolean) -> Unit = {},
) {
    private val queue = Channel<ByteString>(Channel.UNLIMITED)
    private val collected = AtomicBoolean()

    @Volatile
    private var gone: Throwable? = null

    fun offer(chunk: ByteString) {
        queue.trySend(chunk)
    }

    fun end(cause: Throwable? = null) {
        queue.close(cause)
    }

    /** Nobody gets what is left, also when all of it is here: how much had arrived is not for a handler to depend on (B6). */
    fun drop(cause: Throwable) {
        gone = cause
        queue.close(cause)
        // The client may take long to send the rest, and until then the exchange is here and this with it.
        while (queue.tryReceive().isSuccess) Unit
    }

    val chunks: Flow<ByteString> = flow {
        if (!collected.compareAndSet(false, true)) throw StreamConsumed()
        var complete = false
        try {
            while (true) {
                gone?.let { throw it }
                var next = queue.tryReceive()
                if (!next.isSuccess && !next.isClosed) {
                    loop.onLoop(more)
                    next = queue.receiveCatching()
                }
                if (next.isClosed) {
                    next.exceptionOrNull()?.let { throw it }
                    break
                }
                emit(next.getOrThrow())
            }
            complete = true
        } finally {
            ended(complete)
        }
    }
}
