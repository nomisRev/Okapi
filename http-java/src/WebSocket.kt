package http.java

import http.ConnectionFailed
import http.Origin
import http.WebSocket
import http.WebSocketClient
import http.WebSocketMessage
import http.framing
import http.target
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket as JavaSocket
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.bytestring.ByteString

// The JDK has a separate builder for WebSocket. Its HTTP request builder hook does not run here.
internal fun javaWebSockets(client: HttpClient, default: Origin?) = WebSocketClient { request, limit, handle ->
    val origin = requireNotNull(request.origin ?: default) { "A WebSocket needs an origin on the request or the client" }
    val scheme = if (origin.secure) "wss" else "ws"
    val uri = URI("$scheme://${origin.authority}${request.target()}")
    val builder = client.newWebSocketBuilder()
    request.headers.forEach { name, value -> if (!framing(name)) builder.header(name, value) }
    val socket = JdkSocket(limit)
    try {
        socket.open(builder, uri)
        socket.handle()
        socket.finish()
    } finally {
        socket.abort()
    }
}

// One outstanding request at a time. The JDK supplies fragments and answers control frames.
// Ask for another fragment immediately, or wait until the caller takes the finished message.
private class JdkSocket(private val limit: Int) : JavaSocket.Listener, WebSocket {
    private val incoming = Channel<WebSocketMessage>(1)
    private val fragments = ByteArrayOutputStream()
    private val writing = Mutex()
    private val closed = CompletableDeferred<Unit>()
    @Volatile private var socket: JavaSocket? = null
    @Volatile private var stopping = false

    suspend fun open(builder: JavaSocket.Builder, uri: URI) {
        // The builder future and the listener can deliver the socket in either order.
        // Keep both paths so cancellation before resumption can still abort it.
        socket = builder.buildAsync(uri, this).answered()
    }

    override fun onOpen(webSocket: JavaSocket) {
        socket = webSocket
        if (stopping) webSocket.abort() else webSocket.request(1)
    }

    override fun onText(webSocket: JavaSocket, data: CharSequence, last: Boolean): Nothing? {
        val bytes = data.toString().encodeToByteArray()
        append(webSocket, bytes.size, last, true) { fragments.write(bytes) }
        return null
    }

    override fun onBinary(webSocket: JavaSocket, data: ByteBuffer, last: Boolean): Nothing? {
        append(webSocket, data.remaining(), last, false) {
            val bytes = ByteArray(data.remaining())
            data.get(bytes)
            fragments.write(bytes)
        }
        return null
    }

    private inline fun append(webSocket: JavaSocket, size: Int, last: Boolean, text: Boolean, add: () -> Unit) {
        if (stopping) return
        if (size > limit - fragments.size()) {
            incoming.close(ConnectionFailed("The WebSocket message exceeds $limit bytes"))
            abort()
            return
        }
        add()
        if (!last) return webSocket.request(1)
        val bytes = fragments.toByteArray()
        fragments.reset()
        incoming.trySend(if (text) WebSocketMessage.Text(bytes.decodeToString()) else WebSocketMessage.Binary(ByteString(bytes)))
    }

    override suspend fun receive(): WebSocketMessage? {
        val next = incoming.receiveCatching()
        next.exceptionOrNull()?.let { throw it }
        return next.getOrNull()?.also { socket?.request(1) }
    }

    override suspend fun send(message: WebSocketMessage) {
        // The JDK accepts one outstanding data write.
        writing.withLock {
            val peer = checkNotNull(socket)
            when (message) {
                is WebSocketMessage.Text -> peer.sendText(message.text, true)
                is WebSocketMessage.Binary -> peer.sendBinary(ByteBuffer.wrap(message.bytes.toByteArray()), true)
            }.answered()
        }
    }

    override fun onError(webSocket: JavaSocket, error: Throwable) {
        incoming.close(ConnectionFailed("The WebSocket failed", error))
        closed.complete(Unit)
    }

    @Synchronized
    override fun onClose(webSocket: JavaSocket, statusCode: Int, reason: String): Nothing? {
        incoming.close()
        closed.complete(Unit)
        return null // The JDK sends the reply.
    }

    suspend fun finish() {
        val peer = checkNotNull(socket)
        // RFC 6455, 7.1.1. When onClose returns the JDK can send the reply itself.
        // Do not let that happen between checking the peer and starting our close.
        val sent = synchronized(this) {
            if (peer.isInputClosed || stopping) return
            stopping = true
            peer.sendClose(JavaSocket.NORMAL_CLOSURE, "")
        }
        // RFC 6455, 7.1.2. Drain any unread messages to reach the peer's close.
        withTimeoutOrNull(5000) {
            sent.answered()
            peer.request(Long.MAX_VALUE)
            closed.await()
        }
    }

    fun abort() {
        stopping = true
        socket?.let { if (!it.isInputClosed) it.abort() }
    }
}
