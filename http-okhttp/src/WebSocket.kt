package http.okhttp

import http.ConnectionFailed
import http.Headers
import http.Method
import http.Request
import http.Status
import http.WebSocket
import http.WebSocketClient
import http.WebSocketMessage
import http.WebSocketRefused
import http.framing
import http.target
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.bytestring.ByteString
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request as OkRequest
import okhttp3.Response
import okhttp3.WebSocket as OkSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import okio.utf8Size

internal fun okHttpWebSockets(client: OkHttpClient, configure: OkRequest.Builder.() -> Unit): WebSocketClient =
    object : WebSocketClient {
        override suspend fun connect(request: Request, maxMessageBytes: Int, handle: suspend WebSocket.() -> Unit) {
            val sent = OkRequest.Builder().url(request.url()).withHeaders(request.headers).apply(configure).build()
            client.open(sent, maxMessageBytes) { handle() }
        }

        override suspend fun connect(
            request: Request,
            maxMessageBytes: Int,
            prepare: suspend (Method) -> Headers,
            handle: suspend WebSocket.(Headers) -> Unit,
        ) {
            check(client.interceptors.isEmpty()) { "An OkHttp interceptor can rewrite or repeat a signed WebSocket handshake" }
            // RFC 6455, 4.1 and RFC 9449, 4.2. OkHttp forces HTTP/1.1. Its URL parser can remove dot segments.
            val url = request.url()
            val builder = OkRequest.Builder().url(url)
            require(builder.build().url.toString() == url) { "OkHttp would change the signed WebSocket target" }
            val prepared = builder.withHeaders(prepare(Method.GET)).build()
            val sent = prepared.newBuilder().apply(configure).build()
            check(sent.method == "GET" && sent.url == prepared.url && sent.header("Host") == null &&
                prepared.headers.names().all { name -> sent.headers(name) == prepared.headers(name) }) {
                "The OkHttp request hook must preserve the signed WebSocket request"
            }
            currentCoroutineContext().ensureActive()
            signed.open(sent, maxMessageBytes) { headers ->
                // RFC 6455, 4.1. OkHttp can call onOpen even as it queues a 1010 close.
                if (!sent.accepts(headers)) throw ConnectionFailed("The peer selected an unoffered WebSocket protocol or extension")
                handle(headers)
            }
        }

        private val signed by lazy {
            client.newBuilder()
                .followRedirects(false)
                .retryOnConnectionFailure(false)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .cache(null)
                .addInterceptor { chain ->
                    val attempt = SingleAttempt(chain.cookieJar)
                    chain.call().addEventListener(attempt)
                    chain.withCookieJar(attempt).proceed(chain.request())
                }
                .build()
        }
    }

private fun Request.url(): String {
    val origin = requireNotNull(origin) { "A WebSocket needs an origin on the request or the client" }
    return "$origin${target()}"
}

private fun OkRequest.Builder.withHeaders(headers: Headers): OkRequest.Builder = apply {
    headers.forEach { name, value -> if (!framing(name)) addHeader(name, value) }
}

private fun OkRequest.accepts(response: Headers): Boolean {
    val protocols = response.all("Sec-WebSocket-Protocol")
    if (protocols.isNotEmpty()) {
        val selected = protocols.singleOrNull() ?: return false
        if (selected.isEmpty() || headers("Sec-WebSocket-Protocol").none { field ->
                field.split(',').any { it.trim() == selected }
            }) return false
    }
    // RFC 7692, 7.1. OkHttp offers only permessage-deflate with no parameters.
    val extensions = response.all("Sec-WebSocket-Extensions")
    if (extensions.isEmpty()) return true
    val parts = extensions.singleOrNull()?.split(';') ?: return false
    if (!parts.first().trim().equals("permessage-deflate", ignoreCase = true)) return false
    val seen = mutableSetOf<String>()
    for (part in parts.drop(1)) {
        val name = part.substringBefore('=').trim().lowercase()
        if (!seen.add(name)) return false
        when (name) {
            "client_no_context_takeover", "server_no_context_takeover" -> if ('=' in part) return false
            "server_max_window_bits" -> {
                val bits = part.substringAfter('=', "").trim().removeSurrounding("\"")
                if ((8..15).none { it.toString() == bits }) return false
            }
            else -> return false
        }
    }
    return true
}

// OkHttp 5.5.1 can repeat a 503 with Retry-After: 0 even with connection retries off.
// WebSockets skip network interceptors. The bridge asks for cookies inside the follow-up
// loop before every send. Record the decision without calling back into the event listener.
private class SingleAttempt(private val cookies: CookieJar) : EventListener(), CookieJar by cookies {
    private var refusal: ConnectionFailed? = null

    override fun followUpDecision(call: Call, networkResponse: Response, nextRequest: OkRequest?) {
        if (nextRequest != null) refusal = networkResponse.refusal()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        refusal?.let { throw it }
        return cookies.loadForRequest(url)
    }
}

private fun Response.fields(): Headers {
    val fields = Headers.Builder(headers.size)
    for ([name, value] in headers) fields.add(name, value)
    return fields.build()
}

private fun Response.refusal(): ConnectionFailed =
    if (Status.valid(code)) WebSocketRefused(Status(code), fields())
    else ConnectionFailed("Invalid WebSocket handshake status $code")

private suspend fun OkHttpClient.open(request: OkRequest, limit: Int, handle: suspend WebSocket.(Headers) -> Unit) {
    val listener = OkHttpSocket(limit)
    val socket = newWebSocket(request, listener)
    try {
        listener.handle(listener.opened.await())
        listener.finish()
    } finally {
        listener.drop()
        if (!listener.closed.isCompleted) socket.cancel()
    }
}

private class OkHttpSocket(private val limit: Int) : WebSocketListener(), WebSocket {
    private lateinit var socket: OkSocket
    private val incoming = Channel<WebSocketMessage>(1)
    val opened = CompletableDeferred<Headers>()
    val closed = CompletableDeferred<Unit>()

    override fun onOpen(webSocket: OkSocket, response: Response) {
        socket = webSocket
        opened.complete(response.fields())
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
        val failure = when {
            t is WebSocketRefused -> t
            response != null && response.code != 101 -> response.refusal()
            else -> ConnectionFailed("The WebSocket failed: ${t.message}", t)
        }
        // OkHttp closes the refusal body after onFailure returns. Release this call before waking a retry.
        if (response != null) webSocket.cancel()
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
