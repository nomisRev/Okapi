package impl

import bindings.Environment
import bindings.OutgoingHandler
import bindings.Types
import bindings.runtime.ComponentException
import http.*

// The experiment can call only the upstream selected by the host. A caller
// cannot supply a destination in a query parameter or redirect.
internal val upstream by lazy {
    val port = Environment.getEnvironment().toMap()["UPSTREAM_PORT"]?.toIntOrNull()
    if (port == null || port !in 1..65535) null else wasiClient(Origin("http://127.0.0.1:$port"))
}

private fun wasiClient(origin: Origin): HttpClient = HttpClient { request ->
    require(request.origin == null || request.origin == origin)
    val bytes = when (val body = request.body) {
        Content.Empty -> null
        is Content.Bytes -> body.bytes.also { require(it.size <= LIMIT) }
        is Content.Stream -> error("The WASI client only sends bounded bodies")
    }
    try {
        Types.OutgoingRequest(request.headers.toFields()).use { outgoing ->
            outgoing.setMethod(Types.Method.Other(request.method.name)).getOrThrow()
            outgoing.setScheme(if (origin.secure) Types.Scheme.Https else Types.Scheme.Http).getOrThrow()
            outgoing.setAuthority(origin.authority).getOrThrow()
            outgoing.setPathWithQuery(request.target()).getOrThrow()
            val body = outgoing.body().getOrThrow()
            // Transfer the request first. Its body may need the host to start reading.
            var finished = false
            try {
                OutgoingHandler.handle(outgoing, null).getOrThrow().use { future ->
                    if (bytes != null) body.write().getOrThrow().use { it.send(bytes) }
                    finished = true
                    Types.OutgoingBody.finish(body, null).getOrThrow()
                    future.awaitResponse().use { it.response() }
                }
            } finally {
                if (!finished) body.close()
            }
        }
    } catch (e: ComponentException) {
        e.releaseStreamError()
        throw ConnectionFailed("WASI HTTP request failed", e)
    }
}

private suspend fun Types.FutureIncomingResponse.awaitResponse(): Types.IncomingResponse {
    while (true) {
        val result = get()
        if (result != null) return result.getOrThrow().getOrThrow()
        subscribe().awaitReady()
    }
}

private suspend fun Types.IncomingResponse.response(): Response {
    val headers = headers().use { it.toHeaders() }
    val content = consume().getOrThrow().use { body ->
        body.stream().getOrThrow().use { it.readBounded() }
    } ?: throw ConnectionFailed("Upstream body exceeds $LIMIT bytes")
    return Response(Status(status().toInt()), headers, content)
}

internal fun Headers.toFields(): Types.Fields {
    val fields = Types.Fields()
    try {
        forEach { name, value ->
            if (!framing(name)) fields.append(name, value.map { it.code.toUByte() }).getOrThrow()
        }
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
