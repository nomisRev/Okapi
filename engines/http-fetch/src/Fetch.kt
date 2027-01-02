@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

import http.LengthMismatch
import http.StreamOver
import http.Connection
import http.ConnectionFailed
import http.Content
import http.HttpClient
import http.HttpHandler
import http.Method
import http.Origin
import http.Request
import http.Trailers
import http.Response
import http.Status
import http.framing
import http.originOrNull
import http.requestOrNull
import http.target
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.js.Promise
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.await
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.io.bytestring.ByteString

// The engine of a JavaScript runtime. Such a runtime has one way to send a request, `fetch`,
// and its servers have one shape: a function from a `Request` to a `Response`, which the runtime calls for each request.
// A browser has the first, Cloudflare Workers and Deno have both, and on Node the second is a few lines away.

/**
 * A client with `fetch`: `fetchClient("https://api.example.com")`.
 *
 * A request goes to its [Request.origin]. A request without one goes to [origin], and in a browser, where no [origin] is given,
 * to the origin of the page. Without any of them the request is refused with an [IllegalArgumentException].
 *
 * A request is all sent before its response is handed over: that is what `fetch` does.
 * A response of which the body is a stream holds its connection until the collection of the stream ends, in any way.
 * The [HttpClient] ends the collection of every stream with the call that it was opened for, so this engine has no timer for a stream that nobody reads.
 *
 * The runtime has a say that no engine can take from it:
 *
 * - It opens and keeps the connections, and it chooses the version of HTTP and everything of TLS.
 * - It undoes the coding of a response that has `Content-Encoding`. The body arrives decoded, so this engine takes
 *   `Content-Encoding` and `Content-Length` out of such a response: they are not about the bytes that arrive.
 * - A browser does not send `Cookie`, `Host`, `Origin`, `User-Agent` and the like for a page, does not show `Set-Cookie`,
 *   asks the server for its permission before a request to another origin (CORS), and sends a streamed request only over HTTP/2.
 * - A browser does not show a redirect: what it hands over has no status and nothing else, and this client fails it with [ConnectionFailed].
 *   A worker and a server show the redirect as it is.
 * - Paths with `.` or `..` segments are refused. Bun's built-in Fetch also requires us to refuse
 *   paths starting with `//`, since it sends them with only one leading slash.
 *
 * A WebSocket uses the runtime's WebSocket constructor. Browsers cannot set request headers for it.
 * Deno accepts them directly. On Node a request with headers needs the npm package `ws@8.23.4`.
 * A proof-bound WebSocket uses `ws@8.23.4` on both Node and Deno to sign the selected handshake
 * and read its response headers. A browser cannot open a proof-bound WebSocket.
 * The runtime assembles each message before the size check. A socket with 64 unread messages closes
 * if another arrives, since the WebSocket API cannot pause input.
 *
 * @param fetch what to call in the place of `fetch`: a function, as a test gives, or an object with a `fetch` method,
 *   as a service binding of Cloudflare is. This affects HTTP requests only.
 * @param nodeHttp2WebSockets use `node:http2` and `ws@8.23.4` on Node or Deno. Each WebSocket opens
 *   its own HTTP/2 session and requires the peer to advertise extended CONNECT (RFC 8441, 3–5).
 */
fun fetchClient(origin: String? = null, fetch: JsAny? = null, nodeHttp2WebSockets: Boolean = false): HttpClient {
    val default = (origin ?: pageOrigin())?.let { Origin(it) }
    val sockets = RuntimeWebSocketClient(nodeHttp2WebSockets)
    return HttpClient(sockets, default) { request -> exchange(request, request.origin ?: default, fetch) }
}

/** The methods that `fetch` refuses, whatever their case (Fetch standard, 2.2.1: a forbidden method). */
private val FORBIDDEN: Set<String> = ["CONNECT", "TRACE", "TRACK"]

/** `GET` and `HEAD`, whose requests have no body. */
private val Method.bodiless: Boolean get() = this == Method.GET || this == Method.HEAD

private val Content.empty: Boolean get() = this == Content.Empty || (this is Content.Bytes && bytes.size == 0)

private fun bunFetch(fetch: JsAny?): Boolean = js("typeof Bun !== 'undefined' && (fetch == null || fetch === globalThis.fetch)")

private suspend fun exchange(request: Request, origin: Origin?, fetch: JsAny?): Response {
    requireNotNull(origin) { "The request does not say where it goes, and this client was given no origin: Request(…, origin = …), or fetchClient(\"https://…\")." }
    // The Fetch standard forbids these, and the runtime would throw a `TypeError` that does not say why.
    require(request.method.name.uppercase() !in FORBIDDEN) { "`fetch` cannot send a request of the method ${request.method}: the Fetch standard forbids CONNECT, TRACE and TRACK." }
    // `fetch` takes a URL, which removes these, escaped or not (RFC 3986, 5.2.4): the request would go to another path.
    require(request.path.none { it == "." || it == ".." }) { "`fetch` cannot send the path /${request.path.joinToString("/")}: a URL removes the segments `.` and `..`." }
    // RFC 3986, 3.3. Bun 1.5 preserves empty leading segments in Request.url but collapses them on the wire.
    if (request.path.size > 1 && request.path.first().isEmpty()) {
        require(!bunFetch(fetch)) { "Bun's fetch cannot send a path starting with // unchanged." }
    }
    // `fetch` throws a `TypeError` for one. Another engine sends it: RFC 9110, 9.3.1 and 9.3.2, says that a client SHOULD NOT, and some servers ask for it.
    require(!request.method.bodiless || request.body.empty) { "A request of ${request.method} cannot have a body here: `fetch` does not send one." }
    val controller = newAbortController()
    val pairs = newPairs()
    request.headers.forEach { name, value -> if (!framing(name)) addPair(pairs, name, value) }
    // Made here and not by `fetch`, whose `TypeError` for a header is the one of a connection that failed.
    val headers = try {
        newHeaders(pairs)
    } catch (e: Throwable) {
        throw IllegalArgumentException("The runtime refuses a header of the request: ${e.message}", e)
    }
    // Full duplex: the request is sent while the response arrives, so that a server can answer with the stream of the request.
    // The sending is not a child of the call, which would wait for it. It ends with the response instead (C2).
    val sending = Job()
    var failed: Throwable? = null
    val sent = when (val content = request.body) {
        Content.Empty -> null
        is Content.Bytes -> if (content.bytes.size == 0) null else content.bytes.toJs()
        is Content.Stream -> {
            val leaving = leaving()
            // In the context of the caller: the stream of the request is collected there (B4).
            CoroutineScope(currentCoroutineContext().minusKey(Job) + sending).launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    leaving.send(content.chunks, content.length, "request")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // The stream of the request threw, or lied about its length: the call fails with that, or the body of its response does.
                    failed = e
                    abort(controller)
                }
            }
            leaving.stream
        }
    }
    sending.complete()
    // The stream failed before its first chunk, or lied about its length with it: nothing is sent.
    failed?.let { throw it }
    val answered = try {
        fetch(fetch, origin.toString() + request.target(), request.method.name, headers, sent, signalOf(controller)).await()!!
    } catch (e: Throwable) {
        sending.cancel()
        abort(controller)
        throw failed ?: if (e is CancellationException) e else ConnectionFailed("The request to $origin failed: ${e.message}", e)
    }
    // The stream of the request failed before its response was handed over: a server that answered the broken request
    // with an error of its own does not hide that from the caller.
    failed?.let { abort(controller); throw it }
    // A redirect that a browser hides has the status 0: there is no response to read. See `fetchClient`.
    val code = statusOf(answered)
    if (!Status.valid(code)) {
        sending.cancel()
        abort(controller)
        throw ConnectionFailed("The request to $origin was redirected, and the browser does not show where: a redirect is followed by the code that sent the request, and here the browser does not let it.")
    }
    val arrived = fieldsOf(headersOf(answered))
    // A body with a coding arrives decoded: see `fetchClient`.
    val responseHeaders = if ("Content-Encoding" !in arrived) arrived else arrived.without("Content-Encoding").without("Content-Length")
    val stream = bodyOf(answered)
    val length = responseHeaders["Content-Length"]?.toLongOrNull()
    // The response is all here, or its reader has left: the rest of the request is not sent.
    val body = try {
        when {
            stream == null -> Content.Empty.also { sending.cancel() }
            length != null && length <= WHOLE_AT_MOST -> whole(answered) { abort(controller) }.also { sending.cancel() }
            else -> Arriving(stream).let { arriving -> Content.Stream(length, flow {
                try {
                    // One for the response: a second collection is refused by it (B2).
                    arriving.chunks.collect { emit(it) }
                } catch (e: ConnectionFailed) {
                    throw failed ?: e
                } finally {
                    sending.cancel()
                }
            }) }
        }
    } catch (e: ConnectionFailed) {
        sending.cancel()
        throw failed ?: e
    }
    return Response(Status(code), responseHeaders, body, trailers = Trailers.Unavailable)
}

private suspend fun whole(message: JsAny, cancelled: () -> Unit = {}): Content {
    val bytes = try {
        bytesOf(message).await()!!.toByteString()
    } catch (e: Throwable) {
        cancelled()
        throw if (e is CancellationException) e else ConnectionFailed("The connection ended before the body did: ${e.message}", e)
    }
    return if (bytes.size == 0) Content.Empty else Content.Bytes(bytes)
}

/** A body on its way out: a `ReadableStream`, and the chunks that go into it when its reader asks for one. */
private class Leaving(val stream: JsAny, private val controller: JsAny, private val wanted: Channel<Unit>) {
    /** Sends [chunks], and fails with an [IllegalStateException] when they are not the [length] bytes that they said (B3). */
    suspend fun send(chunks: Flow<ByteString>, length: Long?, what: String) {
        try {
            var written = 0L
            chunks.collect { chunk ->
                if (chunk.size > 0) {
                    written += chunk.size
                    if (length != null && written > length) throw LengthMismatch(what, length, written)
                    // The next chunk is made when the reader waits for it: a slow reader is a slow stream.
                    wanted.receive()
                    // A reader that left while this chunk was made wants no more of it.
                    if (!enqueue(controller, chunk.toJs())) throw CancellationException("The reader of the stream left")
                }
            }
            if (length != null && written != length) throw LengthMismatch(what, length, written)
            close(controller)
        } catch (e: Throwable) {
            // A body that ends before its end is one that failed: its reader is told, and does not take it for a whole one.
            fail(controller, e.message ?: e.toString())
            throw e
        }
    }
}

/** [cancelled] is called when the reader of the stream leaves. */
private fun leaving(cancelled: () -> Unit = {}): Leaving {
    val wanted = Channel<Unit>(Channel.CONFLATED)
    val made = newStream({ wanted.trySend(Unit) }, cancelled)
    return Leaving(made[0]!!, made[1]!!, wanted)
}

/**
 * [handler] as the function that a JavaScript runtime calls for a request: `(Request) => Promise<Response>`.
 * It is what `export default { fetch }` is on Cloudflare Workers, and the argument of `Deno.serve`.
 *
 * An exchange is one coroutine of [scope]: it calls [handler], and then it collects the stream of the response.
 * A client that goes away cancels it: the runtime says so with the signal of the request, or by leaving the body of the response.
 * A [scope] that is cancelled cancels it too, and a client that still waits for its answer is told 503.
 * A [kotlinx.coroutines.CoroutineExceptionHandler] in [scope] is told what a handler failed with: the client is told 500.
 * The exchanges are under a supervisor of their own, so one that fails ends neither the others nor [scope].
 * A handler may return a WebSocket on Deno and Cloudflare Workers. The exchange then lives until
 * the socket closes, the handler returns or the scope is cancelled.
 *
 * What such a runtime does not give a handler:
 *
 * - Who is calling. The function gets a request and nothing of its connection, so [http.connection] is `null`.
 *   Cloudflare says the address of the client in the header `CF-Connecting-IP`. [denoServer] and [nodeServer] do know the peer.
 * - A request that is not a request of the web. The runtime has read it before the handler sees it: a path with `.` or `..`
 *   has lost those segments, a header that came twice is one line with a comma, and what the runtime does not accept is answered by it.
 * - A say over the connection. Whether it is kept, when it is closed and how a response is cut into chunks is the runtime's,
 *   and so are the limits on the time and the size of an exchange.
 *
 * [Request.origin] is the one of the URL of the request, which is where the client sent it.
 */
fun fetchHandler(scope: CoroutineScope, handler: HttpHandler): (JsAny) -> Promise<JsAny?> {
    val exchanges = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    return { request -> exchange(exchanges, handler, request, null, originOrNull(originOf(request))) }
}

internal fun exchange(scope: CoroutineScope, handler: HttpHandler, incoming: JsAny, connection: Connection?, origin: Origin?): Promise<JsAny?> =
    Promise { resolve, _ ->
        var detached = false
        val exchange = scope.launch(connection ?: EmptyCoroutineContext, start = CoroutineStart.UNDISPATCHED) {
            answer(handler, incoming, origin, { detached = true }) { resolve(it) }
        }
        whenAborted(incoming) { if (!detached) exchange.cancel(CancellationException("The client is gone")) }
    }

private suspend fun answer(handler: HttpHandler, incoming: JsAny, origin: Origin?, detach: () -> Unit, respond: (JsAny) -> Unit) {
    var failure: Throwable? = null
    var responded = false
    try {
        val name = methodOf(incoming)
        val stream = bodyOf(incoming)
        val headers = requestHeaders(incoming)
        val length = headers["Content-Length"]?.toLongOrNull()
        // Any token is a method: one that no route declares goes to the routes like any other.
        // A body that breaks off is a client that is gone (S9). Deno says so with the body before it aborts the signal.
        val exchange = currentCoroutineContext()[Job]
        val gone = { e: ConnectionFailed -> exchange?.cancel(CancellationException("The client is gone", e)); CancellationException("The client is gone", e) }
        // The response is sent: the body of the request is gone with its exchange (B6).
        var answered = false
        val over = "The request is gone: its response was sent."
        val request = if (!Method.valid(name)) null else Method(name).let {
            val body = when {
                stream == null -> Content.Empty
                length != null && length <= WHOLE_AT_MOST -> try { whole(incoming) } catch (e: ConnectionFailed) { throw gone(e) }
                else -> {
                    // Read ahead, as Netty does: a runtime that reads a connection only for a reader (Deno) does not see a client leave otherwise.
                    val ahead = readAhead(stream, WHOLE_AT_MOST.toInt()) { exchange?.cancel(CancellationException("The client is gone")) }
                    // One for the exchange: a second collection is refused by it (B2).
                    val arriving = Arriving(ahead)
                    Content.Stream(length, flow {
                        if (answered) throw StreamOver(over)
                        try {
                            arriving.chunks.collect { if (answered) throw StreamOver(over); emit(it) }
                        } catch (e: ConnectionFailed) {
                            throw gone(e)
                        }
                    })
                }
            }
            requestOrNull(it, targetOf(incoming), headers, body, origin)
        }
        if (request == null) {
            // A request that this engine cannot read is not a request for the handler.
            responded = true
            return respond(newResponse(null, Status.BadRequest.code, newPairs()))
        }
        val response = try {
            val answer = handler(request)
            if (answer.trailers !== Trailers.Empty && answer.trailers !== Trailers.Unavailable) throw UnsupportedOperationException("Fetch cannot send response trailers")
            val upgrade = answer.webSocket
            if (answer.status == Status.SwitchingProtocols && upgrade != null) {
                // Only Node's listener has already checked :protocol (RFC 8441, 4).
                upgrade.refusal(request, extendedConnect = canUpgrade(incoming) && request.method == Method.CONNECT)
                    ?: if (canUpgrade(incoming) || runtimeUpgrade(incoming)) answer else Response(Status.NotImplemented)
            } else if (request.method == Method.CONNECT && canUpgrade(incoming) && answer.status.kind == Status.Kind.Successful) {
                // RFC 9110, 9.3.6. Only a WebSocket answer may open this tunnel.
                Response(Status.BadRequest)
            } else {
                // RFC 9110, 15.2: a 1xx is an interim response, and never the final one. A handler cannot answer with one.
                check(answer.status.kind != Status.Kind.Informational) { "The handler answered ${answer.status.code}, which is not a final response (RFC 9110, 15.2)." }
                answer
            }
        } catch (e: Throwable) {
            // A cancellation that is not the exchange's own is a failure of the handler: a timeout it set, for one.
            if (e is CancellationException) currentCoroutineContext().ensureActive()
            failure = e
            Response(Status.InternalServerError)
        }
        val status = response.status
        val out = newPairs()
        response.headers.forEach { name, value -> if (!framing(name) && !name.equals("Trailer", ignoreCase = true)) addPair(out, name, value) }
        if (status == Status.SwitchingProtocols) {
            val upgrade = checkNotNull(response.webSocket)
            // Deno can abort synchronously during upgrade. On Node the stream can close
            // before ws delivers the Close event. The session now owns disconnection.
            detach()
            if (!canUpgrade(incoming)) {
                return serveRuntimeSocket(incoming, out, upgrade) {
                    responded = true
                    respond(it)
                }
            }
            // The Node listener has handed this socket to ws. It must not write an HTTP response.
            return serveWebSocket(incoming, out, upgrade) {
                responded = true
                respond(incoming)
            }
        }
        // To HEAD, and with these statuses, a response has no body, whatever the handler answered.
        // A 205 has none either: a server must not send content with it (RFC 9110, 15.3.6), and `fetch` takes none.
        val reset = status == Status.ResetContent
        val bodiless = request.method == Method.HEAD || status.bodiless || reset
        val body = response.body
        if (body is Content.Stream && !bodiless) {
            body.length?.let { addPair(out, "Content-Length", it.toString()) }
            val leaving = leaving(cancelled = { exchange?.cancel(CancellationException("The client is gone")) })
            // The response is handed over before the first chunk: a client of events waits for it.
            respond(newResponse(leaving.stream, status.code, out, "Content-Encoding" in response.headers))
            responded = true
            leaving.send(body.chunks, body.length, "response")
        } else {
            val bytes = (body as? Content.Bytes)?.bytes?.takeIf { !bodiless && it.size > 0 }
            when {
                // Its length is 0, which says that there is none (RFC 9110, 15.3.6).
                reset -> addPair(out, "Content-Length", "0")
                // None in a 304, which could say only the length of the 200 that it stands for (RFC 9110, 8.6 and 15.4.5).
                body is Content.Bytes && status != Status.NoContent && status != Status.NotModified -> addPair(out, "Content-Length", body.bytes.size.toString())
            }
            respond(newResponse(bytes?.toJs(), status.code, out, "Content-Encoding" in response.headers))
            responded = true
        }
        answered = true
    } catch (e: Throwable) {
        if (e is CancellationException && !currentCoroutineContext().isActive) {
            // The exchange was cancelled before it had an answer. A client that is gone does not read this one,
            // and a client of a server that stops is told that it can ask again.
            if (!responded) respond(newResponse(null, Status.ServiceUnavailable.code, newPairs()))
            throw e
        }
        if (failure == null) failure = e
        if (!responded) respond(newResponse(null, Status.InternalServerError.code, newPairs()))
    }
    // To the scope: its exception handler, or the one of the runtime.
    failure?.let { throw if (it is CancellationException) IllegalStateException("The handler was cancelled, and not by its exchange", it) else it }
}
