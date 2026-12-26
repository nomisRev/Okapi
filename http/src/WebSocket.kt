package http

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.io.encoding.Base64
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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

/** A credential for one socket. With [proof], the security must put its credential in headers. */
class WebSocketCredential<out C>(val value: C, val proof: WebSocketHandshake? = null)

/** Prepare all application headers for the actual handshake, including the credential and its proof. */
fun interface WebSocketHandshake {
    suspend fun prepare(request: Request): Headers

    /** Observe a refusal. Returning true requests one more handshake, at most once per call. */
    suspend fun challenge(status: Status, headers: Headers): Boolean = false

    /** Observe the successful handshake before the session starts. */
    suspend fun accepted(headers: Headers) {}
}

/**
 * An engine's client handshake. Run [connect]'s block once on success, in the caller's
 * lifetime. A refused connection fails with an IOException before the block runs.
 */
fun interface WebSocketClient {
    suspend fun connect(request: Request, maxMessageBytes: Int, handle: suspend WebSocket.() -> Unit)

    /**
     * Call [prepare] once with GET or extended CONNECT after negotiation, before sending anything
     * for this request. Use the returned headers with the unchanged target. Never follow redirects.
     * On refusal throw [WebSocketRefused]. Only after validating the handshake, call [handle]
     * with the response headers. Each invocation owns one attempt.
     */
    suspend fun connect(
        request: Request,
        maxMessageBytes: Int,
        prepare: suspend (Method) -> Headers,
        handle: suspend WebSocket.(Headers) -> Unit,
    ): Unit = error("This engine cannot prepare a proof for a WebSocket handshake")
}

private enum class Opening { AwaitingMethod, Preparing, Ready, Done }

@OptIn(ExperimentalAtomicApi::class)
internal suspend fun <A> WebSocketClient.openSocket(
    request: Request,
    limit: Int,
    proof: WebSocketHandshake?,
    block: suspend WebSocket.() -> A,
): A {
    var retried = false
    while (true) {
        // An escaped callback from a refused attempt cannot sign or open the next one.
        val state = AtomicReference(if (proof == null) Opening.Ready else Opening.AwaitingMethod)
        var result: Result<A>? = null
        val opened: suspend WebSocket.(Headers) -> Unit = { headers ->
            check(state.compareAndSet(Opening.Ready, Opening.Done)) { "Open the WebSocket once after preparing its handshake" }
            proof?.accepted(headers)
            result = Result.success(session(block))
        }
        try {
            if (proof == null) connect(request, limit) { opened(Headers.Empty) }
            else connect(request.copy(headers = []), limit, { method ->
                // RFC 6455, 4.1 and RFC 8441, 5. Only the method can change after negotiation.
                require(method == Method.GET || method == Method.CONNECT) { "A WebSocket uses GET or CONNECT" }
                check(state.compareAndSet(Opening.AwaitingMethod, Opening.Preparing)) { "Prepare a WebSocket handshake once" }
                val headers = proof.prepare(request.copy(method = method))
                currentCoroutineContext().ensureActive()
                check(state.compareAndSet(Opening.Preparing, Opening.Ready)) { "The WebSocket handshake is over" }
                headers
            }, opened)
            return checkNotNull(result) { "The WebSocket engine returned without opening a connection" }.getOrThrow()
        } catch (refusal: WebSocketRefused) {
            // A signer or the session itself can throw this exception too. Only a prepared,
            // unopened attempt can receive a challenge (RFC 9449, 9).
            if (proof == null || !state.compareAndSet(Opening.Ready, Opening.Done)) throw refusal
            currentCoroutineContext().ensureActive()
            if (!proof.challenge(refusal.status, refusal.headers) || retried) throw refusal
            currentCoroutineContext().ensureActive()
            retried = true
        } finally {
            state.store(Opening.Done)
        }
    }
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
