package http.wasi

import bindings.OutgoingHandler
import bindings.Streams
import bindings.Types
import bindings.runtime.ComponentException
import http.*
import wasi.awaitReady

/** Send a request to its explicit origin, or [origin]. Finish uploading before reading the bounded response. */
fun wasiClient(origin: Origin? = null, maxBodyBytes: Int = 65536): HttpClient = HttpClient { request ->
    val destination = requireNotNull(request.origin ?: origin) { "A WASI request needs an origin" }
    val content = request.body
    require(maxBodyBytes >= 0 && (content.sizeOrNull() ?: 0) <= maxBodyBytes)
    try {
        Types.OutgoingRequest(request.headers.toFields(content.sizeOrNull())).use { outgoing ->
            outgoing.setMethod(Types.Method.Other(request.method.name)).getOrThrow()
            outgoing.setScheme(if (destination.secure) Types.Scheme.Https else Types.Scheme.Http).getOrThrow()
            outgoing.setAuthority(destination.authority).getOrThrow()
            outgoing.setPathWithQuery(request.target()).getOrThrow()
            // Transfer the request first. Its body may need the host to start reading.
            outgoing.body().getOrThrow().use { body ->
                OutgoingHandler.handle(outgoing, null).getOrThrow().use { future ->
                    try {
                        if (content !== Content.Empty) body.send(content, "request", maxBodyBytes)
                        Types.OutgoingBody.finish(body, null).getOrThrow()
                    } catch (e: ComponentException) {
                        // The host can stop accepting an upload when the peer
                        // has already answered, e.g. 413. Read that response.
                        if (e.value != Streams.StreamError.Closed) throw e
                        body.close()
                    }
                    future.awaitResponse().use { it.response(maxBodyBytes) }
                }
            }
        }
    } catch (e: ComponentException) {
        e.releaseStreamError()
        throw ConnectionFailed("WASI HTTP request failed (${e.value?.let { it::class.simpleName }})", e)
    }
}

private suspend fun Types.FutureIncomingResponse.awaitResponse(): Types.IncomingResponse {
    while (true) {
        val result = get()
        if (result != null) return result.getOrThrow().getOrThrow()
        subscribe().awaitReady()
    }
}

private suspend fun Types.IncomingResponse.response(limit: Int): Response {
    val headers = headers().use { it.toHeaders() }
    val content = consume().getOrThrow().use { body ->
        body.stream().getOrThrow().use { it.readBounded(limit) }
    } ?: throw ConnectionFailed("Upstream body exceeds $limit bytes")
    return Response(Status(status().toInt()), headers, content)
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
