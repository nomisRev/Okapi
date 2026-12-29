package http.java

import kotlinx.coroutines.flow.onStart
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
import java.net.URI
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.jdk9.asFlow
import kotlinx.coroutines.jdk9.asPublisher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.io.bytestring.ByteString
import java.net.http.HttpClient as JavaHttpClient

/**
 * A client on the JDK's [java.net.http.HttpClient], built with [client] and closed where the scope ends:
 * `javaClient("https://api.example.com") { connectTimeout(Duration.ofSeconds(5)) }`.
 *
 * The JDK's client does the work, with its own defaults: see [javaClient] with a client of your own.
 * [HttpClient.webSocket] uses the JDK's separate HTTP/1.1 WebSocket builder. Pass headers
 * on the message itself because the HTTP [request] hook does not run for WebSockets.
 * The JDK can retry a GET after a lost connection. This engine refuses proof-bound sockets before sending.
 *
 * @param origin where a request goes that does not say: `https://api.example.com`.
 * @param request called for each request, after the engine has set its method, URI, headers and body: `{ timeout(Duration.ofSeconds(10)) }`.
 * @param client the builder of the JDK's client: its version, TLS, proxy, redirects, executor and timeouts.
 */
context(resources: ResourceScope)
suspend fun javaClient(
    origin: String? = null,
    request: HttpRequest.Builder.() -> Unit = {},
    client: JavaHttpClient.Builder.() -> Unit = {},
): HttpClient {
    val built = resources.install({ JavaHttpClient.newBuilder().apply(client).build() }) { built, _ -> built.close() }
    return javaClient(built, origin, request)
}

/**
 * A client on [client], a [java.net.http.HttpClient] that is yours to close.
 *
 * What the JDK's client does is what this one does, and nothing is added to it:
 *
 * - It speaks HTTP/2 by default, over TLS when the server agrees, and asks for it with `Upgrade: h2c` without TLS. It keeps the connections,
 *   and opens another when the server's streams run out.
 * - It writes `Connection`, `Content-Length`, `Expect`, `Host`, `Transfer-Encoding` and `Upgrade` itself, so those of a request are not
 *   sent: they are the engine's (H3 in docs/engines.md).
 * - It does not follow a redirect unless it was built to.
 * - It hands a response over when its request is all sent, over HTTP/1.1 and HTTP/2: it is not full duplex (C3 in docs/engines.md).
 *
 * A response of which the body is a stream holds its connection until the collection of the stream ends, in any way. Cancelling a call
 * cancels its exchange in the JDK's client.
 *
 * @param origin where a request goes that does not say: `https://api.example.com`.
 * @param request called for each request, after the engine has set its method, URI, headers and body.
 */
fun javaClient(client: JavaHttpClient, origin: String? = null, request: HttpRequest.Builder.() -> Unit = {}): HttpClient {
    val default = origin?.let { Origin(it) }
    return HttpClient(javaWebSockets(client), default) { message ->
        val to = message.origin ?: default
        requireNotNull(to) { "The request does not say where it goes, and this client was given no origin: Request(…, origin = …), or javaClient(\"https://…\")." }
        val builder = HttpRequest.newBuilder(URI("$to${message.target()}"))
        message.headers.forEach { name, value -> if (!framing(name) && name.lowercase() !in RESTRICTED) builder.header(name, value) }
        // What the stream of the request threw: the call fails with it, and not with the JDK's IOException around it.
        var broken: Throwable? = null
        val publisher = when (val body = message.body) {
            Content.Empty -> BodyPublishers.noBody()
            is Content.Bytes -> if (body.bytes.size == 0) BodyPublishers.noBody() else BodyPublishers.ofByteArray(body.bytes.toByteArray())
            is Content.Stream -> {
                val length = body.length
                // A length is a promise, which fails the call with a LengthMismatch (B3 in docs/engines.md). The JDK's client checks it
                // too, with an IOException that would say the network failed.
                val chunks = flow {
                    var sent = 0L
                    body.chunks.collect { chunk ->
                        sent += chunk.size
                        if (length != null && sent > length) throw LengthMismatch("request", length, sent)
                        if (chunk.size > 0) emit(ByteBuffer.wrap(chunk.toByteArray()))
                    }
                    if (length != null && sent != length) throw LengthMismatch("request", length, sent)
                    // Read in the caller's context, and not on the JDK's thread that asks for the next chunk: what Unconfined would do.
                }.catch { broken = it; throw it }.asPublisher(currentCoroutineContext().minusKey(Job))
                // The JDK's client takes no length of 0 for a publisher.
                if (length == null || length == 0L) BodyPublishers.fromPublisher(chunks) else BodyPublishers.fromPublisher(chunks, length)
            }
        }
        fun failed(e: Throwable): Throwable = broken ?: ConnectionFailed("The request to $to failed: ${e.message ?: e}", e)
        builder.method(message.method.name, publisher).apply(request)
        val answer = try {
            client.sendAsync(builder.build(), BodyHandlers.ofPublisher()).answered()
        } catch (e: IOException) {
            throw failed(e)
        }
        val headers = Headers.Builder()
        for ([name, values] in answer.headers().map()) if (!name.startsWith(":")) for (value in values) headers.add(name, value)
        val length = answer.headers().firstValueAsLong("content-length").let { if (it.isPresent) it.asLong else null }
        // A stream is collected once (B2 in docs/engines.md): the JDK refuses a second subscriber too, with an IllegalStateException of its own.
        val collected = AtomicBoolean()
        val chunks = answer.body().asFlow().onStart { if (!collected.compareAndSet(false, true)) throw StreamConsumed() }.map { buffers ->
            val all = ByteArray(buffers.sumOf { it.remaining() })
            var at = 0
            for (buffer in buffers) buffer.remaining().let { buffer.get(all, at, it); at += it }
            ByteString(all)
        }.catch { e -> throw if (e is IOException) failed(e) else e }
        val body = Content(chunks, length)
        // A short body whose length is said is handed over whole, as the other engines do (B1 in docs/engines.md).
        val whole = length != null && length <= 64 * 1024 && message.method != Method.HEAD
        Response(Status(answer.statusCode()), headers.build(), if (whole) Content(body.toByteString()) else body, trailers = Trailers.Unavailable)
    }
}

/** What the JDK's client writes itself and refuses from who calls it, past the headers of the framing (H1 in docs/engines.md). */
private val RESTRICTED: Set<String> = ["expect", "upgrade"]

/** `await()` of kotlinx-coroutines calls `cancel(false)`, and the JDK's client cancels an exchange for `cancel(true)` only. */
internal suspend fun <A> CompletableFuture<A>.answered(): A = suspendCancellableCoroutine { waiting ->
    whenComplete { value, e -> if (e == null) waiting.resume(value) else waiting.resumeWithException(if (e is CompletionException) e.cause ?: e else e) }
    waiting.invokeOnCancellation { cancel(true) }
}
