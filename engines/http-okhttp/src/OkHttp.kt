package http.okhttp

import java.util.concurrent.atomic.AtomicBoolean
import arrow.fx.coroutines.ResourceScope
import http.LengthMismatch
import http.framing
import http.StreamConsumed
import http.ConnectionFailed
import http.Content
import http.Headers
import http.HttpClient
import http.Method
import http.Origin
import http.Trailers
import http.Response
import http.Status
import http.target
import http.toByteString
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext
import http.callWaitsFor
import kotlinx.coroutines.channels.Channel
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.io.bytestring.ByteString
import okhttp3.Call
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.coroutines.executeAsync
import okio.BufferedSink

/**
 * A client on OkHttp, built with [client] and closed where the scope ends: `okHttpClient("https://api.example.com") { callTimeout(10, TimeUnit.SECONDS) }`.
 *
 * OkHttp does the work, with its own defaults but one: a redirect is returned as it is, as every client of this library returns it
 * (docs/engines.md, 8.2), and is not followed. OkHttp would send the body of a request again to where a 307 or a 308 says, which
 * for a token request is the secret of the client and its refresh token (RFC 6749, 3.2). `{ followRedirects(true) }` has it follow them.
 * See [okHttpClient] with a client of your own.
 * [HttpClient.webSocket] uses OkHttp's HTTP/1.1 handshake and runs the [request] hook.
 * A signed handshake requires a client without application interceptors. The hook must preserve the method,
 * URL and headers. Redirects, cached responses, authenticators and automatic retries are disabled for that call.
 * OkHttp reassembles a message before the client can check its size.
 *
 * @param origin where a request goes that does not say: `https://api.example.com`.
 * @param duplex the stream of a request goes on as its response is read (C3 in docs/engines.md). OkHttp does that over HTTP/2 only, and
 *   fails a call that a server answers in HTTP/1.1 with "Duplex connections are not supported for HTTP/1".
 * @param blocking where OkHttp's reads of a response, and its writes of a duplex request, block their thread.
 * @param request called for each request, after the engine has set its URL, method, headers and body: `{ tag(…) }`.
 * @param client the builder of OkHttp's client: its protocols, TLS, timeouts, pool, interceptors and redirects.
 */
context(resources: ResourceScope)
suspend fun okHttpClient(
    origin: String? = null,
    duplex: Boolean = false,
    blocking: CoroutineContext = Dispatchers.IO,
    request: Request.Builder.() -> Unit = {},
    client: OkHttpClient.Builder.() -> Unit = {},
): HttpClient {
    val built = resources.install({ OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).apply(client).build() }) { built, _ ->
        built.dispatcher.executorService.shutdown()
        built.connectionPool.evictAll()
    }
    return okHttpClient(built, origin, duplex, blocking, request)
}

/**
 * A client on [client], an [OkHttpClient] that is yours to close.
 *
 * What OkHttp does is what this one does, and nothing is added to it:
 *
 * - It speaks HTTP/2 over TLS when the server agrees, and HTTP/1.1 without TLS. It keeps the connections, and opens another when the
 *   server's streams run out.
 * - It follows redirects, unless it was built with `followRedirects(false)`: build it so for a client that carries a secret or a
 *   token, since OkHttp sends the body of a request again to where a 307 or a 308 says. The other [okHttpClient] does.
 * - It asks for gzip, and undoes it: such a response arrives without `Content-Encoding` and `Content-Length`.
 * - It refuses a header value of a request with a character outside of US-ASCII but the tab, with an [IllegalArgumentException]
 *   (H3 in docs/engines.md).
 * - It sends a request of a method other than `GET` and `HEAD` with a body, empty if it has none: `Content-Length: 0`.
 * - It hands a response over when its request is all sent: it is not full duplex (C3 in docs/engines.md).
 * - It writes `Content-Length`, `Transfer-Encoding`, `Connection`, `Keep-Alive` and `Host` itself, so those of a request are not sent
 *   (H1 in docs/engines.md).
 *
 * A response of which the body is a stream holds its connection until the collection of the stream ends, in any way. Cancelling a call
 * cancels it in OkHttp.
 *
 * OkHttp's reads and writes block their thread, and no code of the caller runs in them: they are done in [blocking], `Dispatchers.IO`
 * unless it is given another. The stream of a request is read in the context of its call, and handed to OkHttp chunk by chunk.
 *
 * @param origin where a request goes that does not say: `https://api.example.com`.
 * @param duplex the stream of a request goes on as its response is read (C3 in docs/engines.md). OkHttp does that over HTTP/2 only, and
 *   fails a call that a server answers in HTTP/1.1 with "Duplex connections are not supported for HTTP/1".
 * @param blocking where OkHttp's reads of a response, and its writes of a duplex request, block their thread.
 * @param request called for each request, after the engine has set its URL, method, headers and body.
 */
fun okHttpClient(
    client: OkHttpClient,
    origin: String? = null,
    duplex: Boolean = false,
    blocking: CoroutineContext = Dispatchers.IO,
    request: Request.Builder.() -> Unit = {},
): HttpClient {
    val default = origin?.let { Origin(it) }
    return HttpClient(okHttpWebSockets(client, request), default) { message ->
        val to = message.origin ?: default
        requireNotNull(to) { "The request does not say where it goes, and this client was given no origin: Request(…, origin = …), or okHttpClient(\"https://…\")." }
        val builder = Request.Builder().url("$to${message.target()}")
        message.headers.forEach { name, value -> if (!framing(name)) builder.addHeader(name, value) }
        // What the stream of the request threw: the call fails with it, and not with OkHttp's IOException around it.
        var broken: Throwable? = null
        var stream: Streamed? = null
        val body: RequestBody? = when (val content = message.body) {
            Content.Empty -> null
            is Content.Bytes -> content.bytes.toByteArray().toRequestBody()
            is Content.Stream -> Streamed(content, duplex).also { stream = it }
        }
        // OkHttp takes no body for GET and HEAD, and wants one for the other methods: an empty body is none, and none is an empty one.
        val bodiless = message.method == Method.GET || message.method == Method.HEAD
        val sent = if (bodiless) body?.takeUnless { it.contentLength() == 0L } else body ?: ByteArray(0).toRequestBody()
        builder.method(message.method.name, sent).apply(request)
        fun failed(e: Throwable): Throwable = broken ?: ConnectionFailed("The request to $to failed: ${e.message ?: e}", e)
        val call = client.newCall(builder.build())
        val streamed = stream
        val answer = if (streamed != null && duplex) {
            // The sending goes on after the head of the response: the call holds it, and not this coroutine (C2 in docs/engines.md).
            val sending = CoroutineScope(currentCoroutineContext().minusKey(Job)).async(start = CoroutineStart.UNDISPATCHED) {
                streamed.write(blocking, call) { broken = it }
            }
            val answer = try {
                call.executeAsync()
            } catch (e: Throwable) {
                sending.cancel()
                throw if (e is IOException) failed(e) else e
            }
            callWaitsFor(sending)
            answer
        } else coroutineScope {
            // The stream of the request is read here, in the caller's context, and OkHttp's thread writes what it hands over.
            val sending = streamed?.let { launch { it.read { broken = it } } }
            try {
                call.executeAsync()
            } catch (e: Throwable) {
                sending?.cancel()
                throw if (e is IOException) failed(e) else e
            }
        }
        val headers = Headers.Builder()
        for ([name, value] in answer.headers) headers.add(name, value)
        val length = answer.body.contentLength().takeIf { it >= 0 }
        // A stream is collected once (B2 in docs/engines.md).
        val collected = AtomicBoolean()
        val trailers = CompletableDeferred<Headers>()
        val chunks = flow {
            if (!collected.compareAndSet(false, true)) throw StreamConsumed()
            answer.use { response ->
                val source = response.body.source()
                val buffer = ByteArray(16 * 1024)
                coroutineScope {
                    // A read blocks, and a cancelled collection ends it by cancelling the call.
                    var done = false
                    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            if (!done) call.cancel()
                        }
                    }
                    try {
                        while (true) {
                            val read = try {
                                withContext(blocking) { source.read(buffer) }
                            } catch (e: IOException) {
                                // The watcher can interrupt a blocked read with an HTTP/2 CANCEL reset.
                                currentCoroutineContext().ensureActive()
                                throw failed(e)
                            }
                            if (read == -1) break
                            emit(ByteString(buffer, 0, read))
                        }
                        val fields = Headers.Builder()
                        for ([name, value] in response.trailers()) fields.add(name, value)
                        trailers.complete(fields.build())
                        done = true
                    } finally {
                        watcher.cancel()
                    }
                }
            }
        }
        val content = Content(chunks, length)
        // A short body whose length is said is handed over whole, as the other engines do (B1 in docs/engines.md).
        val whole = length != null && length <= 64 * 1024 && message.method != Method.HEAD
        Response(Status(answer.code), headers.build(), if (whole) Content(content.toByteString()) else content,
            trailers = Trailers.received(answer.headers.values("Trailer").flatMap { it.split(',').map(String::trim) }) { trailers.await() })
    }
}

/**
 * A stream of a request. The caller's coroutine reads it with [read], and OkHttp's thread writes each chunk in [writeTo]: one chunk at a time,
 * as the connection takes them. A [duplex] one is written by the caller's coroutine with [write], after [writeTo] has handed it the sink.
 */
private class Streamed(private val content: Content.Stream, private val duplex: Boolean) : RequestBody() {
    private val chunks = Channel<ByteString>()
    private val sink = CompletableDeferred<BufferedSink>()

    /** Writes the stream to the sink of a duplex request, and closes the sink at its end. A stream that fails cancels [call]. */
    suspend fun write(blocking: CoroutineContext, call: Call, broke: (Throwable) -> Unit) {
        val length = content.length
        // What fails while OkHttp writes is OkHttp's. What fails otherwise is the stream's, an IOException of its own included.
        var writing = false
        try {
            val out = sink.await()
            var sent = 0L
            content.chunks.collect { chunk ->
                sent += chunk.size
                if (length != null && sent > length) throw LengthMismatch("request", length, sent)
                if (chunk.size > 0) withContext(blocking) {
                    writing = true
                    out.write(chunk.toByteArray())
                    out.flush()
                    writing = false
                }
            }
            if (length != null && sent != length) throw LengthMismatch("request", length, sent)
            writing = true
            withContext(blocking) { out.close() }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } catch (e: Throwable) {
            // OkHttp's, from a write: the call fails with it, as the response does.
            if (writing) throw e
            broke(e)
            call.cancel()
            throw e
        }
    }

    suspend fun read(broke: (Throwable) -> Unit) {
        val length = content.length
        try {
            var sent = 0L
            content.chunks.collect { chunk ->
                sent += chunk.size
                // A length is a promise, which fails the call with a LengthMismatch (B3 in docs/engines.md).
                if (length != null && sent > length) throw LengthMismatch("request", length, sent)
                if (chunk.size > 0) chunks.send(chunk)
            }
            if (length != null && sent != length) throw LengthMismatch("request", length, sent)
            chunks.close()
        } catch (e: CancellationException) {
            chunks.cancel(e)
            throw e
        } catch (e: Throwable) {
            broke(e)
            chunks.close(e)
        }
    }

    override fun contentType(): MediaType? = null

    override fun contentLength(): Long = content.length ?: -1

    // A stream is collected once (B2 in docs/engines.md), so OkHttp does not send it again for a redirect or a retry.
    override fun isOneShot(): Boolean = true

    override fun isDuplex(): Boolean = duplex

    /** On OkHttp's thread, which waits here for each chunk: no code of the caller runs in it. A duplex stream is written by [write]. */
    override fun writeTo(sink: BufferedSink) {
        if (duplex) {
            this.sink.complete(sink)
            return
        }
        try {
            runBlocking {
                for (chunk in chunks) {
                    sink.write(chunk.toByteArray())
                    sink.flush()
                }
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Throwable) {
            // What the stream threw: the call fails with it, from the caller's side.
            throw IOException(e)
        } finally {
            // A write that failed leaves the stream with nobody to take its chunks.
            chunks.cancel()
        }
    }
}

