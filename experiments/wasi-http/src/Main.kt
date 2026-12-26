package impl

import bindings.IncomingHandler
import bindings.Streams
import bindings.Types
import bindings.runtime.ComponentException
import http.*
import kotlin.coroutines.Continuation
import kotlin.coroutines.startCoroutine
import kotlinx.coroutines.Job
import kotlinx.io.bytestring.ByteString

private const val LIMIT = 65536

private val hello = Endpoint(Method.GET, "hello", ok(text())) { Query.string("name") }
private val echo = Endpoint(Method.POST, "echo", ok(bytes())) { bytes().limit(LIMIT.toLong()) }

private val app = routes(
    hello.server { "Hello, $it!" },
    echo.server { it },
)

object IncomingHandlerImpl : IncomingHandler {
    override fun handle(request: Types.IncomingRequest, responseOut: Types.ResponseOutparam) {
        val response = request.use {
            try {
                it.exchange()
            } catch (e: Exception) {
                Response(Status.InternalServerError)
            }
        }
        responseOut.send(response)
    }
}

private fun Types.IncomingRequest.exchange(): Response {
    val bad = Response(Status.BadRequest)
    val scheme = when (scheme()) {
        Types.Scheme.Http -> Scheme.Http
        Types.Scheme.Https -> Scheme.Https
        else -> return bad
    }
    val origin = originOrNull(scheme, authority() ?: return bad) ?: return bad
    val fields = Headers.Builder()
    headers().use {
        for ([name, value] in it.entries()) {
            fields.add(name, CharArray(value.size) { i -> value[i].toInt().toChar() }.concatToString())
        }
    }
    val request = requestOrNull(method().http(), pathWithQuery() ?: return bad, fields.build(), origin = origin) ?: return bad
    val body = consume().getOrThrow().use { incoming ->
        incoming.stream().getOrThrow().use { it.readBounded() }
    } ?: return Response(Status.ContentTooLarge)
    val response = answer(request.copy(body = body))
    // RFC 9110, 9.3.2. The router can use a GET endpoint for HEAD.
    return if (request.method == Method.HEAD) response.copy(body = Content.Empty) else response
}

// The component entry point is synchronous. Only handlers that complete
// before returning are supported until we can drive a WASI poll loop.
private fun answer(request: Request): Response {
    val job = Job()
    var result: Result<Response>? = null
    try {
        app.startCoroutine(request, Continuation(job) { result = it })
        val response = result?.getOrThrow() ?: return Response(Status.NotImplemented)
        when (val content = response.body) {
            is Content.Stream -> return Response(Status.NotImplemented)
            is Content.Bytes -> if (content.bytes.size > LIMIT) return Response(Status.InternalServerError)
            Content.Empty -> Unit
        }
        return response
    } finally {
        job.cancel()
    }
}

private fun Types.Method.http(): Method = when (this) {
    Types.Method.Get -> Method.GET
    Types.Method.Head -> Method.HEAD
    Types.Method.Post -> Method.POST
    Types.Method.Put -> Method.PUT
    Types.Method.Delete -> Method.DELETE
    Types.Method.Connect -> Method.CONNECT
    Types.Method.Options -> Method.OPTIONS
    Types.Method.Trace -> Method.TRACE
    Types.Method.Patch -> Method.PATCH
    is Types.Method.Other -> Method(value)
}

// Only Closed means EOF. Read one byte beyond the limit even when there is no length.
private fun Streams.InputStream.readBounded(): Content? {
    val bytes = ByteArray(LIMIT)
    var size = 0
    while (true) {
        val chunk = blockingRead((LIMIT - size + 1).toULong()).getOrElse { e ->
            if ((e as? ComponentException)?.value == Streams.StreamError.Closed) {
                return if (size == 0) Content.Empty else Content(ByteString(bytes, 0, size))
            }
            throw e
        }
        if (chunk.size > LIMIT - size) return null
        for (byte in chunk) bytes[size++] = byte.toByte()
    }
}

private fun Types.ResponseOutparam.send(response: Response) {
    val fields = Types.Fields()
    response.headers.forEach { name, value ->
        if (!framing(name)) fields.append(name, value.map { it.code.toUByte() }).getOrThrow()
    }
    val outgoing = Types.OutgoingResponse(fields)
    outgoing.setStatusCode(response.status.code.toUShort()).getOrThrow()
    val body = outgoing.body().getOrThrow()
    Types.ResponseOutparam.set(this, Result.success(outgoing))
    try {
        body.write().getOrThrow().use { output ->
            val bytes = (response.body as? Content.Bytes)?.bytes ?: return@use
            // wasi:io/streams, output-stream.blocking-write-and-flush. Wasmtime
            // traps on writes above 4096 bytes even when the response is bounded.
            for (offset in 0 until bytes.size step 4096) {
                val chunk = List(minOf(4096, bytes.size - offset)) { bytes[offset + it].toUByte() }
                output.blockingWriteAndFlush(chunk).getOrThrow()
            }
        }
    } catch (e: Exception) {
        body.close()
        throw e
    }
    Types.OutgoingBody.finish(body, null).getOrThrow()
}
