@file:OptIn(ExperimentalWasmJsInterop::class)

package http.fetch

import http.StreamConsumed
import http.ConnectionFailed
import http.Headers
import kotlin.coroutines.cancellation.CancellationException
import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.unsafe.UnsafeByteStringApi
import kotlinx.io.bytestring.unsafe.UnsafeByteStringOperations

// What this engine says in JavaScript. A value of JavaScript is a `JsAny` here: the names of the functions say what it is.

/** A body of which the length is said, and is not more than this, is read whole: the handler gets `Content.Bytes`. */
internal const val WHOLE_AT_MOST = 64L * 1024

// Bytes cross as a string with one character for each byte. A string crosses in one call, and a byte array does not cross at all.

private fun bytesOfBinary(binary: String): JsAny =
    js("(() => { const n = binary.length; const bytes = new Uint8Array(n); for (let i = 0; i < n; i++) bytes[i] = binary.charCodeAt(i); return bytes; })()")

private fun binaryOfBytes(bytes: JsAny): String =
    js("(() => { let binary = ''; for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192)); return binary; })()")

/** A `Uint8Array` with these bytes. */
internal fun ByteString.toJs(): JsAny {
    val chars = CharArray(size)
    for (index in 0 until size) chars[index] = (this[index].toInt() and 0xFF).toChar()
    return bytesOfBinary(chars.concatToString())
}

/** The bytes of a `Uint8Array`. */
@OptIn(UnsafeByteStringApi::class)
internal fun JsAny.toByteString(): ByteString {
    val binary = binaryOfBytes(this)
    return UnsafeByteStringOperations.wrapUnsafe(ByteArray(binary.length) { binary[it].code.toByte() })
}

internal fun newPairs(): JsAny = js("[]")

// Kotlin/JS 2.5.0 drops the operand of `void` in a Unit-returning js() call.
internal fun addPair(pairs: JsAny, name: String, value: String): Unit = js("pairs.push([name, value])")

/** The runtime checks each name and each value, and throws a `TypeError` for one that cannot be sent. */
internal fun newHeaders(pairs: JsAny): JsAny = js("new Headers(pairs)")

private fun flatPairs(headers: JsAny): JsArray<JsString?> = js("Array.from(headers).flat()")

/** The entries of a `Headers`: a name that came twice is here once, with its values after each other and a comma between them. */
internal fun fieldsOf(headers: JsAny): Headers {
    val flat = flatPairs(headers)
    val fields = Headers.Builder(flat.length / 2)
    for (i in 0 until flat.length / 2) fields.add(flat[i * 2].toString(), flat[i * 2 + 1].toString())
    return fields.build()
}

internal fun headersOf(message: JsAny): JsAny = js("message.headers")

// Workers rewrites Accept-Encoding to "br, gzip". A service binding may instead
// supply its own preferences. Only undo the host's replacement on incoming requests.
internal fun requestHeaders(request: JsAny): Headers {
    val headers = fieldsOf(headersOf(request))
    if (headers["Accept-Encoding"] != "br, gzip") return headers
    val original = clientAcceptEncoding(request) ?: return headers
    return headers.without("Accept-Encoding") + ("Accept-Encoding" to original)
}

private fun clientAcceptEncoding(request: JsAny): String? =
    js("request.cf && request.cf.clientAcceptEncoding != null ? request.cf.clientAcceptEncoding : null")

internal fun bodyOf(message: JsAny): JsAny? = js("message.body")

/** All the bytes of a `Request` or a `Response`, as a `Uint8Array`. */
internal fun bytesOf(message: JsAny): Promise<JsAny?> = js("message.arrayBuffer().then(buffer => new Uint8Array(buffer))")

internal fun methodOf(request: JsAny): String = js("request.method")

/** The path and the query of a `Request`, as they were sent. */
// The target as it came where the server has it (`nodeServer`), and else as the runtime's WHATWG URL has it.
internal fun targetOf(request: JsAny): String =
    js("(() => { if (typeof request.typedHttpTarget === 'string') return request.typedHttpTarget; const url = new URL(request.url); return url.pathname + url.search; })()")

/** The scheme, the host and the port of the URL of a `Request`: `https://api.example.com`. */
internal fun originOf(request: JsAny): String = js("new URL(request.url).origin")

/** The origin of the page, in a browser. A worker and a server have no page. */
internal fun pageOrigin(): String? = js("(typeof location !== 'undefined' && location && typeof location.origin === 'string' && location.origin.startsWith('http')) ? location.origin : null")

internal fun whenAborted(request: JsAny, aborted: () -> Unit): Unit =
    js("request.signal.aborted ? aborted() : request.signal.addEventListener('abort', () => aborted(), { once: true })")

internal fun statusOf(response: JsAny): Int = js("response.status")

// Workers otherwise applies Content-Encoding a second time, even to precompressed files.
internal fun newResponse(body: JsAny?, status: Int, headers: JsAny, encoded: Boolean = false): JsAny =
    js("new Response(body, encoded ? { status, headers, encodeBody: 'manual' } : { status, headers })")

internal fun newAbortController(): JsAny = js("new AbortController()")

internal fun signalOf(controller: JsAny): JsAny = js("controller.signal")

internal fun abort(controller: JsAny): Unit = js("controller.abort()")

/**
 * `fetch`, or what is given in its place: a function, or an object with a `fetch` method, which is what a service binding
 * of Cloudflare is. The method is called on its object, as a binding requires. A redirect is a response like another,
 * where the runtime lets it be one.
 */
internal fun fetch(fetch: JsAny?, url: String, method: String, headers: JsAny, body: JsAny?, signal: JsAny): Promise<JsAny?> = js(
    """(() => {
        const init = body == null ? { method, headers, signal, redirect: 'manual' } : { method, headers, signal, redirect: 'manual', body, duplex: 'half' };
        if (fetch == null) return globalThis.fetch(url, init);
        return typeof fetch === 'function' ? fetch(url, init) : fetch.fetch(url, init);
    })()""",
)

/**
 * A `ReadableStream` that holds nothing: [wanted] is called each time its reader waits for a chunk, and [cancelled] when its reader leaves.
 * The answer is the stream and its controller.
 */
internal fun newStream(wanted: () -> Unit, cancelled: () -> Unit): JsArray<JsAny?> = js(
    "(() => { let controller; const stream = new ReadableStream({ start(c) { controller = c; }, pull() { wanted(); }, cancel() { cancelled(); } }, { highWaterMark: 0 }); return [stream, controller]; })()",
)

/**
 * [stream], read ahead by up to [limit] bytes whether or not anyone reads it, and no further: the runtime reads the
 * connection while a handler does not, and so sees a client that leaves (S9). [broken] is called when the stream fails.
 */
internal fun readAhead(stream: JsAny, limit: Int, broken: () -> Unit): JsAny = js(
    """(() => {
        const reader = stream.getReader();
        // Over: the stream ended, failed, or its reader left. A read that was under way when its reader left is dropped.
        let over = false;
        return new ReadableStream({
            pull(c) {
                return reader.read().then(result => {
                    if (over) return;
                    if (result.done) { over = true; c.close(); } else c.enqueue(result.value);
                }, e => {
                    if (!over) { over = true; broken(); c.error(e); }
                });
            },
            cancel(reason) { over = true; return reader.cancel(reason).catch(() => {}); },
        }, new ByteLengthQueuingStrategy({ highWaterMark: limit }));
    })()""",
)

/** `false` when the stream is over: its reader left. */
internal fun enqueue(controller: JsAny, chunk: JsAny): Boolean = js("(() => { try { controller.enqueue(chunk); return true; } catch (e) { return false; } })()")

internal fun close(controller: JsAny): Unit = js("(() => { try { controller.close(); } catch (e) { } })()")

internal fun fail(controller: JsAny, message: String): Unit = js("(() => { try { controller.error(new Error(message)); } catch (e) { } })()")

private fun readerOf(stream: JsAny): JsAny = js("stream.getReader()")

private fun read(reader: JsAny): Promise<JsAny?> = js("reader.read()")

private fun isDone(result: JsAny): Boolean = js("result.done")

private fun chunkOf(result: JsAny): JsAny = js("result.value")

private fun leave(reader: JsAny): Unit = js("reader.cancel().catch(() => {})")

/**
 * The body of a `Request` or a `Response` as it arrives. It is read when its collector asks, so a slow collector is a slow sender.
 * A collector that leaves before the end cancels the stream, and that closes its connection.
 */
internal class Arriving(private val stream: JsAny) {
    private var started = false

    val chunks: Flow<ByteString> = flow {
        if (started) throw StreamConsumed()
        started = true
        val reader = readerOf(stream)
        var complete = false
        try {
            while (true) {
                val result = try {
                    read(reader).await()!!
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    throw ConnectionFailed("The connection ended before the body did: ${e.message}", e)
                }
                if (isDone(result)) break
                emit(chunkOf(result).toByteString())
            }
            complete = true
        } finally {
            if (!complete) leave(reader)
        }
    }
}
