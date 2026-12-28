package http

import arrow.core.raise.Raise
import arrow.core.raise.recover
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.IOException

/** A successful pull or client block can return null. An end has its own branch. */
sealed interface SocketResult<out A> {
    data class Value<A>(val value: A) : SocketResult<A>
}

/** A received Close frame. A missing status is distinct from a missing frame (RFC 6455, 7.1.5–6). */
data class SocketClose(val code: Int?, val reason: String)

@ConsistentCopyVisibility
data class SocketEnd internal constructor(
    val peer: SocketClose? = null,
    val failure: ConnectionFailed? = null,
    val local: SocketClose? = null,
) : SocketResult<Nothing>

context(end: Raise<SocketEnd>)
fun <A> SocketResult<A>.bind(): A = when (this) {
    is SocketResult.Value -> value
    is SocketEnd -> end.raise(this)
}

/** The engine owns framing and write acceptance. Publish completed messages and termination to [inbox]. */
interface WebSocket {
    val inbox: WebSocketInbox
    suspend fun send(message: WebSocketMessage)
}

/** One bounded or demand-driven queue per connection. The engine requests more input in [consumed]. */
@OptIn(ExperimentalAtomicApi::class)
class WebSocketInbox(capacity: Int, private val consumed: () -> Unit = {}) {
    // Prompt cancellation can lose a handoff before next() resumes. Release the
    // engine's read credit in that case too, or the next reader can stall forever.
    private val queue = Channel<WebSocketMessage>(capacity, onUndeliveredElement = { consumed() })
    val messages: SendChannel<WebSocketMessage> get() = queue
    private val terminal = AtomicReference<SocketEnd?>(null)
    internal val ended = CompletableDeferred<SocketEnd>()
    internal val end get() = terminal.load()

    // RFC 6455, 7.1.5 and 7.4.1. 1005 and 1006 are observations, never codes to send.
    fun close(code: Int, reason: String) {
        if (code == 1006) fail(ConnectionFailed("The WebSocket ended without a Close frame"))
        else finish(SocketEnd(peer = SocketClose(code.takeUnless { it == 1005 || it == -1 }, reason)))
    }

    fun fail(failure: ConnectionFailed, local: SocketClose? = null): SocketEnd =
        finish(SocketEnd(failure = failure, local = local))

    private fun finish(result: SocketEnd): SocketEnd {
        if (!terminal.compareAndSet(null, result)) return checkNotNull(end)
        queue.close()
        ended.complete(result)
        return result
    }

    /** Release a backpressured engine writer once the application has left the session. */
    fun discard() = queue.cancel()

    internal suspend fun next(): WebSocketMessage? =
        queue.receiveCatching().getOrNull()?.also { consumed() }
}

typealias WebSocketSession = TypedWebSocket<WebSocketMessage, WebSocketMessage>

/** A single reader shared by the raw and decoded views of this connection. */
internal class Session(@Volatile var peer: WebSocket?) {
    val reader = Mutex()
    val pulling = Mutex()
    fun active(): WebSocket = peer ?: throw StreamOver("The WebSocket block is over.")
}

class TypedWebSocket<R, S> internal constructor(
    private val session: Session,
    private val decode: (WebSocketMessage) -> R,
    private val encode: (S) -> WebSocketMessage,
) {
    /** Available in the handler's finally block even when the peer interrupted other work. */
    val termination: SocketEnd? get() = session.active().inbox.end

    internal fun <I, O> typed(reader: MessageCodec<I>, writer: MessageCodec<O>) =
        TypedWebSocket(session, reader::decode, writer::encode)

    private suspend inline fun <A> reading(block: () -> A): A {
        session.active()
        currentCoroutineContext().ensureActive()
        check(session.reader.tryLock()) { "A WebSocket allows one reader at a time." }
        return try { block() } finally { session.reader.unlock() }
    }

    private suspend fun pull(): SocketResult<R> {
        val inbox = session.active().inbox
        currentCoroutineContext().ensureActive()
        val message = session.pulling.withLock { inbox.next() } ?: return checkNotNull(inbox.end)
        return SocketResult.Value(decode(message))
    }

    /** Inspect the end explicitly, including the peer's close code and reason. */
    suspend fun read(): SocketResult<R> = reading { pull() }

    context(_: Raise<SocketEnd>)
    suspend fun receive(): R = read().bind()

    /** Collect remaining messages sequentially. A peer Close completes the flow, a failure raises. */
    context(end: Raise<SocketEnd>)
    val incoming: Flow<R> get() = flow {
        reading {
            while (true) when (val next = pull()) {
                is SocketResult.Value -> emit(next.value)
                is SocketEnd -> if (next.failure != null) end.raise(next) else break
            }
        }
    }

    context(end: Raise<SocketEnd>)
    suspend fun send(value: S) {
        val socket = session.active()
        currentCoroutineContext().ensureActive()
        socket.inbox.end?.let { end.raise(it) }
        val message = encode(value)
        try {
            socket.send(message)
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            end.raise(socket.inbox.fail(e as? ConnectionFailed ?: ConnectionFailed("The WebSocket write failed", e)))
        }
    }
}

private class Stopped(val end: SocketEnd) : CancellationException("The WebSocket ended")

internal suspend fun <A> WebSocket.session(
    block: suspend context(Raise<SocketEnd>) WebSocketSession.() -> A,
): SocketResult<A> {
    val session = Session(this)
    val socket = WebSocketSession(session, { it }, { it })
    var result: Result<SocketResult<A>>? = null
    // Resume the handler and the monitor in order. A Close queued behind the final
    // message must let the reader process it up to its next suspension. Do not hold
    // a lock across emit, as the collector can itself be waiting for the peer.
    val dispatcher = currentCoroutineContext()[ContinuationInterceptor] as? CoroutineDispatcher
    val serial = if (dispatcher == null || dispatcher === Dispatchers.Unconfined) EmptyCoroutineContext
        else dispatcher.limitedParallelism(1)
    try {
        withContext(serial) {
            val owner = currentCoroutineContext().job
            val monitor = launch {
                val end = inbox.ended.await()
                // Let a pending pull observe the closed queue before interrupting unrelated work.
                session.pulling.withLock { }
                owner.cancel(Stopped(end))
            }
            try {
                // Keep the original application exception across the coroutine boundary.
                result = runCatching {
                    recover({ SocketResult.Value(block(this, socket)) }) { end: SocketEnd -> end }
                }
            } finally {
                monitor.cancel()
            }
        }
    } catch (stop: Stopped) {
        currentCoroutineContext().ensureActive()
        val completed = result
        if (completed == null || completed.exceptionOrNull() is Stopped) return stop.end
        return completed.getOrThrow()
    } finally {
        session.peer = null
    }
    return checkNotNull(result).getOrThrow()
}
