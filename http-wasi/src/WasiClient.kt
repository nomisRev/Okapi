package http.wasi

import bindings.OutgoingHandler
import bindings.Streams
import bindings.Types
import bindings.runtime.ComponentException
import http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.ByteString
import wasi.awaitReady

/**
 * Send a request to its explicit origin, or [origin], inside a [wasi.runWasi] call.
 * [HttpClient.exchange] streams the response as the upload progresses. Reading the
 * whole response with [HttpClient.invoke] needs enough memory for it. Set
 * [maxBodyBytes] to limit each direction, including streams, to that many bytes.
 */
fun wasiClient(origin: Origin? = null, maxBodyBytes: Int? = null): HttpClient = HttpClient { request ->
    val destination = requireNotNull(request.origin ?: origin) { "A WASI request needs an origin" }
    val content = request.body
    require(maxBodyBytes == null || maxBodyBytes >= 0 && (content.sizeOrNull() ?: 0) <= maxBodyBytes)
    try {
        Types.OutgoingRequest(request.headers.toFields(content.sizeOrNull())).use { outgoing ->
            outgoing.setMethod(Types.Method.Other(request.method.name)).getOrThrow()
            outgoing.setScheme(if (destination.secure) Types.Scheme.Https else Types.Scheme.Http).getOrThrow()
            outgoing.setAuthority(destination.authority).getOrThrow()
            outgoing.setPathWithQuery(request.target()).getOrThrow()
            outgoing.exchange(request, maxBodyBytes)
        }
    } catch (e: ComponentException) {
        throw e.connectionFailure()
    }
}

private fun ComponentException.connectionFailure(): ConnectionFailed {
    releaseStreamError()
    return ConnectionFailed("WASI HTTP request failed (${value?.let { it::class.simpleName }})", this)
}

private suspend fun Types.OutgoingRequest.exchange(request: Request, limit: Int?): Response {
    val body = body().getOrThrow()
    // Transfer the request first. The host can then start reading the upload.
    OutgoingHandler.handle(this, null).getOrElse { body.close(); throw it }.use { future ->
        // The response owns the upload (C2). A child of the call could hold
        // the block open forever when the caller ignores the response stream.
        val upload = CoroutineScope(currentCoroutineContext().minusKey(Job)).async(start = CoroutineStart.UNDISPATCHED) {
            body.use {
                try {
                    if (request.body !== Content.Empty) body.send(request.body, "request", limit)
                    Types.OutgoingBody.finish(body, null).getOrThrow()
                } catch (e: ComponentException) {
                    // The peer may have refused the request already (RFC 9112, 9.5).
                    if (e.value != Streams.StreamError.Closed) throw e
                }
            }
        }
        var streaming = false
        try {
            val response = upload.reading {
                future.awaitResponse().use { it.response(request.method, limit, upload) }
            }
            streaming = response.body is Content.Stream
            return response
        } finally {
            if (!streaming) upload.stop()
        }
    }
}

private suspend fun Deferred<Unit>.stop() = withContext(NonCancellable) { cancelAndJoin() }

// Wake a suspended reader if its producer failed. Propagate the original
// exception even if the host also reports that the connection was lost.
private suspend fun <T> Deferred<Unit>.reading(block: suspend () -> T): T = try {
    coroutineScope {
        val reader = coroutineContext.job
        val subscription = this@reading.invokeOnCompletion { if (it != null) reader.cancel() }
        try {
            ensureActive()
            block()
        } finally {
            subscription.dispose()
        }
    }
} catch (e: CancellationException) {
    if (isCancelled) withContext(NonCancellable) { await() }
    throw e
}

private suspend fun Types.FutureIncomingResponse.awaitResponse(): Types.IncomingResponse {
    while (true) {
        val result = get()
        if (result != null) return result.getOrThrow().getOrThrow()
        subscribe().awaitReady()
    }
}

private suspend fun Types.IncomingResponse.response(method: Method, limit: Int?, upload: Deferred<Unit>): Response {
    val status = Status(status().toInt())
    val headers = headers().use { it.toHeaders() }
    val length = headers["Content-Length"]?.toLongOrNull()
    // RFC 9110, 9.3.2 and 15.3.5, 15.3.6, 15.4.5. A HEAD can advertise the GET length.
    if (method == Method.HEAD || status.code in [204, 205, 304] || length == 0L)
        return Response(status, headers)
    if (limit != null && length != null && length > limit) throw ConnectionFailed("Upstream body exceeds $limit bytes")
    val body = consume().getOrThrow()
    // Waiting for even a short body can deadlock a duplex echo. While the
    // upload is open, let the caller decide when to read the next chunk.
    val content = if (upload.isCompleted && length != null && length in 1..65536L) {
        val bytes = body.use { it.stream().getOrThrow().use { input -> input.readBounded(length.toInt()) } }
        if (bytes?.sizeOrNull() != length) throw ConnectionFailed("Wrong upstream body length")
        bytes
    } else body.streamed(length, limit, upload)
    return Response(status, headers, content)
}

private fun Types.IncomingBody.streamed(length: Long?, limit: Int?, upload: Deferred<Unit>): Content {
    var started = false
    return Content(flow {
        if (started) throw StreamConsumed()
        started = true
        try {
            // HttpClient also begins and ends an ignored stream (C6).
            use { body ->
                upload.reading {
                    body.stream().getOrThrow().use { input ->
                        var read = 0L
                        while (true) {
                            val bytes = input.next(16384) ?: break
                            read += bytes.size
                            if (limit != null && read > limit) throw ConnectionFailed("Upstream body exceeds $limit bytes")
                            if (length != null && read > length) throw ConnectionFailed("Wrong upstream body length")
                            emit(ByteString(ByteArray(bytes.size) { bytes[it].toByte() }))
                        }
                        if (length != null && read != length) throw ConnectionFailed("Wrong upstream body length")
                    }
                }
            }
        } catch (e: ComponentException) {
            throw e.connectionFailure()
        } finally {
            upload.stop()
        }
    }, length)
}

internal fun Headers.toFields(length: Long?): Types.Fields {
    val fields = Types.Fields()
    try {
        forEach { name, value ->
            if (!framing(name)) fields.append(name, value.map { it.code.toUByte() }).getOrThrow()
        }
        if (length != null) fields.append("content-length", length.toString().map { it.code.toUByte() }).getOrThrow()
        return fields
    } catch (e: Throwable) {
        fields.close()
        throw e
    }
}

internal fun Types.Fields.toHeaders(): Headers {
    val fields = Headers.Builder()
    for ([name, value] in entries()) {
        fields.add(name, CharArray(value.size) { i -> value[i].toInt().toChar() }.concatToString())
    }
    return fields.build()
}
