package http.okhttp

import http.ConnectionFailed
import http.Origin
import http.WebSocket
import http.WebSocketClient
import http.WebSocketMessage
import http.framing
import http.target
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.bytestring.ByteString
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket as OkSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import okio.utf8Size

internal fun okHttpWebSockets(client: OkHttpClient, default: Origin?, configure: Request.Builder.() -> Unit) =
    WebSocketClient { request, limit, handle ->
        val origin = requireNotNull(request.origin ?: default) { "A WebSocket needs an origin on the request or the client" }
        val builder = Request.Builder().url("$origin${request.target()}")
        request.headers.forEach { name, value -> if (!framing(name)) builder.addHeader(name, value) }
        val listener = OkHttpSocket(limit)
        val socket = client.newWebSocket(builder.apply(configure).build(), listener)
        try {
            listener.opened.await()
            listener.handle()
            listener.finish()
        } finally {
            listener.drop()
            if (!listener.closed.isCompleted) socket.cancel()
        }
    }

private class OkHttpSocket(private val limit: Int) : WebSocketListener(), WebSocket {
    private lateinit var socket: OkSocket
    private val incoming = Channel<WebSocketMessage>(1)
    val opened = CompletableDeferred<Unit>()
    val closed = CompletableDeferred<Unit>()

    override fun onOpen(webSocket: OkSocket, response: Response) {
        socket = webSocket
        opened.complete(Unit)
    }

    override fun onMessage(webSocket: OkSocket, text: String) {
        offer(text.utf8Size()) { WebSocketMessage.Text(text) }
    }

    override fun onMessage(webSocket: OkSocket, bytes: okio.ByteString) {
        offer(bytes.size.toLong()) { WebSocketMessage.Binary(ByteString(bytes.toByteArray())) }
    }

    // OkHttp has one reader thread per socket and delivers complete messages. Hold it here
    // while the application catches up. Leaving the block releases it even on cancellation.
    private inline fun offer(size: Long, message: () -> WebSocketMessage) {
        if (size > limit) {
            incoming.close(ConnectionFailed("The WebSocket message exceeds $limit bytes"))
            socket.close(1009, null) // RFC 6455, 7.4.1.
        } else incoming.trySendBlocking(message())
    }

    override suspend fun receive(): WebSocketMessage? {
        val next = incoming.receiveCatching()
        next.exceptionOrNull()?.let { throw it }
        return next.getOrNull()
    }

    override suspend fun send(message: WebSocketMessage) {
        val sent = when (message) {
            is WebSocketMessage.Text -> socket.send(message.text)
            is WebSocketMessage.Binary -> socket.send(message.bytes.toByteArray().toByteString())
        }
        if (!sent) throw ConnectionFailed("OkHttp refused the WebSocket message")
    }

    override fun onClosing(webSocket: OkSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        incoming.close()
    }

    override fun onClosed(webSocket: OkSocket, code: Int, reason: String) {
        closed.complete(Unit)
    }

    override fun onFailure(webSocket: OkSocket, t: Throwable, response: Response?) {
        val failure = ConnectionFailed("The WebSocket failed: ${t.message}", t)
        opened.completeExceptionally(failure)
        incoming.close(failure)
        closed.complete(Unit)
    }

    fun drop() = incoming.cancel()

    suspend fun finish() {
        // RFC 6455, 7.1.2. Ignore unread messages while waiting for the peer's close.
        drop()
        socket.close(1000, null)
        withTimeoutOrNull(5000) { closed.await() }
    }
}
