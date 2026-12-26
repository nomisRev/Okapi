package http

import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlinx.io.bytestring.ByteString

/** An entire message. The engine joins fragments and answers control frames (RFC 6455, 5.4–6). */
sealed interface WebSocketMessage {
    data class Text(val text: String) : WebSocketMessage
    data class Binary(val bytes: ByteString) : WebSocketMessage
}

/** Valid for the duration of a [webSocket] block. */
interface WebSocket {
    suspend fun send(message: WebSocketMessage)
    /** The next complete message, or null when the peer closes normally. */
    suspend fun receive(): WebSocketMessage?
}

// Keep a socket carried out of the block from waiting on a reader that has already stopped.
private class Session(socket: WebSocket) : WebSocket {
    @Volatile var peer: WebSocket? = socket

    private fun active(): WebSocket = peer ?: throw StreamOver("The WebSocket block is over.")
    override suspend fun send(message: WebSocketMessage) = active().send(message)
    override suspend fun receive(): WebSocketMessage? = active().receive()
}

internal suspend fun <A> WebSocket.session(block: suspend WebSocket.() -> A): A {
    val session = Session(this)
    return try {
        session.block()
    } finally {
        session.peer = null
    }
}

/**
 * An engine's client handshake. Run [connect]'s block once on success, in the caller's
 * lifetime. A refused connection fails with an IOException before the block runs.
 */
fun interface WebSocketClient {
    suspend fun connect(request: Request, maxMessageBytes: Int, handle: suspend WebSocket.() -> Unit)
}

/**
 * Accept a WebSocket on an engine that supports it. Return this from a handler after checking
 * the path and credentials. A browser must be same-origin or in [trusted]. A client
 * without an Origin header still needs whatever authentication the handler requires.
 * [maxMessageBytes] bounds each incoming message, including all its fragments.
 */
fun webSocket(
    trusted: Set<Origin> = [],
    maxMessageBytes: Int = 65536,
    handle: suspend WebSocket.() -> Unit,
): Response {
    require(maxMessageBytes > 0) { "A WebSocket message limit must be positive" }
    return Response(Status.SwitchingProtocols, webSocket = WebSocketUpgrade(trusted, maxMessageBytes) { session(handle) })
}

/** The engine checks the request that actually arrived before switching protocols. */
class WebSocketUpgrade internal constructor(
    private val trusted: Set<Origin>,
    val maxMessageBytes: Int,
    val handle: suspend WebSocket.() -> Unit,
) {
    // RFC 6455, 4.2 and 10.2. A missing Origin is allowed for non-browser clients.
    fun refusal(request: Request, extendedConnect: Boolean = false): Response? {
        val headers = request.headers
        if (request.body !== Content.Empty) return Response(Status.BadRequest)
        if (extendedConnect) {
            // RFC 8441, 4–5. The engine has checked :protocol. No HTTP/1 upgrade or key exchange.
            if (request.method != Method.CONNECT || "Upgrade" in headers || "Connection" in headers)
                return Response(Status.BadRequest)
            if (headers.all("Sec-WebSocket-Version").singleOrNull() != "13")
                return Response(Status.BadRequest, ["Sec-WebSocket-Version" to "13"])
        } else {
            if (request.method != Method.GET || !headers["Upgrade"].equals("websocket", true) ||
                headers.all("Connection").none { members(it).any { token -> token.equals("upgrade", true) } })
                return Response(Status.BadRequest)
            if (headers.all("Sec-WebSocket-Version").singleOrNull() != "13")
                return Response(Status.UpgradeRequired, ["Upgrade" to "websocket", "Sec-WebSocket-Version" to "13"])
            val key = headers.all("Sec-WebSocket-Key").singleOrNull() ?: return Response(Status.BadRequest)
            val valid = try {
                key.length == 24 && Base64.decode(key).size == 16
            } catch (_: IllegalArgumentException) {
                false
            }
            if (!valid) return Response(Status.BadRequest)
        }
        if ("Origin" in headers) {
            val origin = headers.all("Origin").singleOrNull()?.let { originOrNull(it) } ?: return Response(Status.Forbidden)
            if (origin != request.origin && origin !in trusted) return Response(Status.Forbidden)
        }
        return null
    }
}
