package http.netty

import http.ConnectionFailed
import http.LengthMismatch
import http.StreamConsumed
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.onStart
import http.Content
import http.Headers
import http.HttpClient
import http.Method
import http.Origin
import http.Response
import http.Status
import http.engine.TestCertificates
import http.target
import http.toByteString
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient.Version
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse.BodyHandlers
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import kotlinx.coroutines.jdk9.asFlow
import kotlinx.coroutines.jdk9.asPublisher
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.io.bytestring.ByteString

/** An [SSLContext] that trusts [TestCertificates.authority]. */
fun trusting(): SSLContext {
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        setCertificateEntry("ca", CertificateFactory.getInstance("X.509").generateCertificate(TestCertificates.authority.byteInputStream()))
    }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
    return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
}

/** What the JDK's client writes itself, and refuses from who calls it. */
private val framing: Set<String> = ["connection", "content-length", "expect", "host", "upgrade", "transfer-encoding"]

/** `await()` of kotlinx-coroutines calls `cancel(false)`, and the JDK's client ends its request for `cancel(true)` only. */
private suspend fun <A> CompletableFuture<A>.answered(): A = suspendCancellableCoroutine { waiting ->
    whenComplete { value, e -> if (e == null) waiting.resume(value) else waiting.resumeWithException(if (e is CompletionException) e.cause ?: e else e) }
    waiting.invokeOnCancellation { cancel(true) }
}

/** The JDK's client for `https://127.0.0.1:[port]`. It fails when the server does not answer in HTTP/2. */
fun jdkClient(port: Int): HttpClient {
    val jdk = java.net.http.HttpClient.newBuilder().sslContext(trusting()).version(Version.HTTP_2).build()
    return HttpClient { request ->
        val origin: Origin? = request.origin
        val builder = HttpRequest.newBuilder(URI((origin?.toString() ?: "https://127.0.0.1:$port") + request.target()))
        request.headers.forEach { name, value -> if (name.lowercase() !in framing) builder.header(name, value) }
        var broken: Throwable? = null
        val publisher = when (val body = request.body) {
            Content.Empty -> BodyPublishers.noBody()
            is Content.Bytes -> if (body.bytes.size == 0) BodyPublishers.noBody() else BodyPublishers.ofByteArray(body.bytes.toByteArray())
            is Content.Stream -> {
                val length = body.length
                val checked = flow {
                    var sent = 0L
                    body.chunks.collect { chunk ->
                        sent += chunk.size
                        if (length != null && sent > length) throw LengthMismatch("request", length, sent)
                        if (chunk.size > 0) emit(ByteBuffer.wrap(chunk.toByteArray()))
                    }
                    if (length != null && sent != length) throw LengthMismatch("request", length, sent)
                }.catch { broken = it; throw it }.asPublisher(currentCoroutineContext().minusKey(Job))
                if (length == null || length == 0L) BodyPublishers.fromPublisher(checked) else BodyPublishers.fromPublisher(checked, length)
            }
        }
        fun failed(e: Throwable): Throwable = broken ?: ConnectionFailed("The JDK's client failed", e)
        val answer = try {
            jdk.sendAsync(builder.method(request.method.name, publisher).build(), BodyHandlers.ofPublisher()).answered()
        } catch (e: IOException) {
            throw failed(e)
        }
        check(answer.version() == Version.HTTP_2) { "The server answered in ${answer.version()}" }
        val headers = Headers.Builder()
        for ([name, values] in answer.headers().map()) for (value in values) headers.add(name, value)
        val length = answer.headers().firstValueAsLong("content-length").let { if (it.isPresent) it.asLong else null }
        val collected = AtomicBoolean()
        val chunks = answer.body().asFlow().onStart { if (!collected.compareAndSet(false, true)) throw StreamConsumed() }.map { buffers ->
            ByteString(ByteArray(buffers.sumOf { it.remaining() }).also { all -> var at = 0; for (b in buffers) { val n = b.remaining(); b.get(all, at, n); at += n } })
        }.catch { e -> throw if (e is IOException) failed(e) else e }
        val body = Content(chunks, length)
        // As the clients of the engines do: a short body whose length is said is handed over whole (B1).
        Response(Status(answer.statusCode()), headers.build(), if (length != null && length <= 64 * 1024 && request.method != Method.HEAD) Content(body.toByteString()) else body)
    }
}
