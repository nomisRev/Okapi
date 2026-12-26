@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

import http.ConnectionFailed
import http.Origin
import http.Request
import http.WebSocket
import http.WebSocketMessage
import http.WebSocketUpgrade
import http.framing
import http.target
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.onFailure
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal fun runtimeUpgrade(request: JsAny): Boolean =
    js("request instanceof Request && (typeof WebSocketPair === 'function' || typeof globalThis.Deno?.upgradeWebSocket === 'function')")

// Return the runtime's own 101. An ordinary Fetch Response does not accept a status below 200.
private fun accept(request: JsAny, fields: JsAny, listen: (JsAny) -> Unit): JsAny = js(
    """(() => {
        const headers = new Headers(fields);
        for (const name of ['upgrade', 'sec-websocket-extensions', 'sec-websocket-protocol', 'sec-websocket-accept']) headers.delete(name);
        if (typeof WebSocketPair === 'function') {
            const [client, server] = Object.values(new WebSocketPair());
            listen(server);
            server.accept();
            return new Response(null, { status: 101, headers, webSocket: client });
        }
        const { socket, response } = Deno.upgradeWebSocket(request);
        for (const [name, value] of headers) response.headers.append(name, value);
        listen(socket);
        return response;
    })()""",
)

internal suspend fun serveRuntimeSocket(request: JsAny, fields: JsAny, upgrade: WebSocketUpgrade, respond: (JsAny) -> Unit) {
    val exchange = currentCoroutineContext()[Job]
    val socket = RuntimeSocket(upgrade.maxMessageBytes) { exchange?.cancel() }
    try {
        respond(accept(request, fields, socket::listen))
        socket.opened.await()
        upgrade.handle(socket)
    } finally {
        socket.close()
    }
}

private fun deno(): Boolean = js("typeof Deno !== 'undefined'")
private fun node(): Boolean = js("typeof process !== 'undefined' && !!process.versions?.node")
private fun connect(url: String, headers: JsAny): JsAny =
    js("headers.length ? new WebSocket(url, { headers }) : new WebSocket(url)")

internal suspend fun connectWebSocket(
    request: Request,
    origin: Origin?,
    limit: Int,
    http2: Boolean,
    handle: suspend WebSocket.() -> Unit,
) {
    requireNotNull(origin) { "A WebSocket needs an origin on the request or on fetchClient." }
    require(request.path.none { it == "." || it == ".." }) { "A URL would remove a dot segment from the WebSocket path." }
    require(!http2 || node()) { "nodeHttp2WebSockets requires node:http2." }
    require(request.headers.isEmpty() || deno() || node()) { "The browser WebSocket constructor cannot send request headers." }
    val headers = newPairs()
    request.headers.forEach { name, value ->
        if (!framing(name) && !name.startsWith("Sec-WebSocket-", true) && !name.equals("Upgrade", true))
            addPair(headers, name, value)
    }
    val socket = RuntimeSocket(limit) {}
    val url = (if (origin.secure) "wss://" else "ws://") + origin.authority + request.target()
    var pending: JsAny? = null
    try {
        try {
            // Node's built-in WebSocket has the browser signature. Only custom headers and HTTP/2 need ws.
            if (http2 || (!deno() && !request.headers.isEmpty())) {
                pending = connectNode(url, headers, limit, http2, socket::listen, socket::failed)
            } else {
                socket.listen(connect(url, headers))
            }
            socket.opened.await()
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            throw ConnectionFailed("The WebSocket connection to $origin failed: ${e.message}", e)
        }
        handle(socket)
    } finally {
        socket.close()
        if (pending != null) cancelPending(pending)
    }
}

// The browser API delivers complete messages without a pause operation. Check their size before
// copying into Wasm, bound the backlog, and close a socket whose reader cannot keep up.
private class RuntimeSocket(private val limit: Int, private val disconnected: () -> Unit) : WebSocket {
    val opened = CompletableDeferred<Unit>()
    private val incoming = Channel<WebSocketMessage>(64)
    private lateinit var socket: JsAny
    private var closing = false

    fun listen(peer: JsAny) {
        socket = peer
        watch(peer, limit, { opened.complete(Unit) }, { text, bytes ->
            val message = if (text != null) WebSocketMessage.Text(text) else WebSocketMessage.Binary(checkNotNull(bytes).toByteString())
            if (incoming.trySend(message).isFailure) failed("Too many unread WebSocket messages")
        }, ::failed) {
            if (!opened.isCompleted) failed("The socket closed during the handshake")
            incoming.close()
            disconnected()
        }
    }

    fun failed(reason: String) {
        val error = ConnectionFailed(reason)
        if (!incoming.close(error)) return
        opened.completeExceptionally(error)
        close()
        disconnected()
    }

    fun close() {
        if (closing || !::socket.isInitialized) return
        closing = true
        closePeer(socket)
    }

    override suspend fun receive(): WebSocketMessage? =
        incoming.receiveCatching().onFailure { if (it != null) throw it }.getOrNull()

    override suspend fun send(message: WebSocketMessage) {
        // Allow the event loop to drain output even for a writer that never receives.
        while (buffered(socket)) delay(1)
        currentCoroutineContext().ensureActive()
        val data = when (message) {
            is WebSocketMessage.Binary -> message.bytes.toJs()
            is WebSocketMessage.Text -> message.text.toJsString()
        }
        try {
            write(socket, data)
        } catch (e: Throwable) {
            throw ConnectionFailed("The WebSocket could not send a message", e)
        }
    }
}

private fun watch(
    socket: JsAny,
    limit: Int,
    ready: () -> Unit,
    message: (String?, JsAny?) -> Unit,
    fail: (String) -> Unit,
    end: () -> Unit,
): Unit = js(
    """(() => {
        socket.binaryType = 'arraybuffer';
        socket.addEventListener('open', ready, { once: true });
        socket.addEventListener('message', ({ data }) => {
            const text = typeof data === 'string';
            if (text ? data.length > limit || new TextEncoder().encode(data).length > limit : data.byteLength > limit)
                return fail('WebSocket message exceeds ' + limit + ' bytes');
            if (text) message(data, null); else message(null, new Uint8Array(data));
        });
        socket.addEventListener('error', e => fail(e.message || 'WebSocket failed'));
        socket.addEventListener('close', e => {
            if (e.code === 1000 || e.code === 1001 || e.code === 1005) end();
            else fail('WebSocket closed with code ' + e.code);
        }, { once: true });
        if (socket.readyState === 1) ready();
    })()""",
)

private fun closePeer(socket: JsAny): Unit = js("void (socket.readyState < 2 && socket.close(1000))")
private fun buffered(socket: JsAny): Boolean = js("socket.readyState === 1 && socket.bufferedAmount > 65536")
private fun write(socket: JsAny, data: JsAny): Unit =
    js("(() => { if (socket.readyState !== 1) throw Error('WebSocket closed'); socket.send(data); })()")
