package http.okhttp

import arrow.fx.coroutines.ResourceScope
import http.ConnectionFailed
import http.Content
import http.Headers
import http.HttpClient
import http.Method
import http.Origin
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
import kotlinx.coroutines.channels.Channel
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
 * A client on OkHttp, built with [client] and closed where the scope ends: `okHttpClient("https://api.example.com") { followRedirects(false) }`.
 *
 * OkHttp does the work, with its own defaults: see [okHttpClient] with a client of your own.
 *
 * @param origin where a request goes that does not say: `https://api.example.com`.
 * @param request called for each request, after the engine has set its URL, method, headers and body: `{ tag(…) }`.
 * @param client the builder of OkHttp's client: its protocols, TLS, timeouts, pool, interceptors and redirects.
 */
context(resources: ResourceScope)
suspend fun okHttpClient(
    origin: String? = null,
    request: Request.Builder.() -> Unit = {},
    client: OkHttpClient.Builder.() -> Unit = {},
): HttpClient {
    val built = resources.install({ OkHttpClient.Builder().apply(client).build() }) { built, _ ->
        built.dispatcher.executorService.shutdown()
        built.connectionPool.evictAll()
    }
    return okHttpClient(built, origin, request)
}

/**
 * A client on [client], an [OkHttpClient] that is yours to close.
 *
 * What OkHttp does is what this one does, and nothing is added to it:
 *
 * - It speaks HTTP/2 over TLS when the server agrees, and HTTP/1.1 without TLS. It keeps the connections, and opens another when the
 *   server's streams run out.
 * - It follows redirects, unless it was built with `followRedirects(false)`.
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
 * @param origin where a request goes that does not say: `https://api.example.com`.
 * @param request called for each request, after the engine has set its URL, method, headers and body.
 */
fun okHttpClient(client: OkHttpClient, origin: String? = null, request: Request.Builder.() -> Unit = {}): HttpClient {
    val default = origin?.let { Origin(it) }
    return HttpClient { message ->
        val to = message.origin ?: default
        requireNotNull(to) { "The request does not say where it goes, and this client was given no origin: Request(…, origin = …), or okHttpClient(\"https://…\")." }
        val builder = Request.Builder().url("$to${message.target()}")
        message.headers.forEach { name, value -> if (name.lowercase() !in FRAMING) builder.addHeader(name, value) }
        // What the stream of the request threw: the call fails with it, and not with OkHttp's IOException around it.
        var broken: Throwable? = null
        var stream: Streamed? = null
        val body: RequestBody? = when (val content = message.body) {
            Content.Empty -> null
            is Content.Bytes -> content.bytes.toByteArray().toRequestBody()
            is Content.Stream -> Streamed(content).also { stream = it }
        }
        // OkHttp takes no body for GET and HEAD, and wants one for the other methods: an empty body is none, and none is an empty one.
        val bodiless = message.method == Method.GET || message.method == Method.HEAD
        val sent = if (bodiless) body?.takeUnless { it.contentLength() == 0L } else body ?: ByteArray(0).toRequestBody()
        builder.method(message.method.name, sent).apply(request)
        fun failed(e: Throwable): Throwable = broken ?: ConnectionFailed("The request to $to failed: ${e.message ?: e}", e)
        val call = client.newCall(builder.build())
        val answer = coroutineScope {
            // The stream of the request is read here, in the caller's context, and OkHttp's thread writes what it hands over.
            val sending = stream?.let { streamed -> launch { streamed.read { broken = it } } }
            try {
                call.executeAsync()
            } catch (e: Throwable) {
                sending?.cancel()
                throw if (e is IOException) failed(e) else e
            }
        }
        val headers = Headers.Builder()
        for ((name, value) in answer.headers) headers.add(name, value)
        val length = answer.body.contentLength().takeIf { it >= 0 }
        val chunks = flow {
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
                                withContext(Dispatchers.IO) { source.read(buffer) }
                            } catch (e: IOException) {
                                throw failed(e)
                            }
                            if (read == -1) break
                            emit(ByteString(buffer, 0, read))
                        }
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
        Response(Status(answer.code), headers.build(), if (whole) Content(content.toByteString()) else content)
    }
}

/**
 * A stream of a request. The caller's coroutine reads it with [read], and OkHttp's thread writes each chunk in [writeTo]: one chunk at a time,
 * as the connection takes them.
 */
private class Streamed(private val content: Content.Stream) : RequestBody() {
    private val chunks = Channel<ByteString>()

    suspend fun read(broke: (Throwable) -> Unit) {
        val length = content.length
        try {
            var sent = 0L
            content.chunks.collect { chunk ->
                sent += chunk.size
                // A length is a promise, which fails the call with an IllegalStateException (B3 in docs/engines.md).
                check(length == null || sent <= length) { "The stream of the request is longer than the $length bytes that it said." }
                if (chunk.size > 0) chunks.send(chunk)
            }
            check(length == null || sent == length) { "The stream of the request is $sent bytes, and not the $length that it said." }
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

    /** On OkHttp's thread, which waits here for each chunk: no code of the caller runs in it. */
    override fun writeTo(sink: BufferedSink) {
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

/** The headers of the framing, which are the engine's (H1 in docs/engines.md). */
private val FRAMING = setOf("connection", "content-length", "host", "keep-alive", "transfer-encoding")
