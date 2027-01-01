package http.wasi

import bindings.IncomingHandler
import bindings.Streams
import bindings.Types
import bindings.runtime.ComponentException
import http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.bytestring.ByteString
import wasi.runWasi

private const val BUFFER = 65536

/**
 * Adapt an HTTP handler to the host's synchronous incoming-handler entry.
 * By default only bodies with a known length up to 64 KiB are buffered.
 * A request selected for buffering that exceeds this limit gets a 413.
 */
fun wasiHandler(
    handler: HttpHandler,
    bufferRequest: (Request) -> Boolean = { (it.headers["Content-Length"]?.toLongOrNull() ?: Long.MAX_VALUE) <= BUFFER },
): IncomingHandler = object : IncomingHandler {
    override fun handle(request: Types.IncomingRequest, responseOut: Types.ResponseOutparam) = runWasi {
        val input = Input(request)
        try {
            val response = try {
                input.exchange(handler, bufferRequest)
            } catch (e: ComponentException) {
                e.releaseStreamError()
                Response(Status.BadRequest)
            } catch (e: CancellationException) {
                IllegalStateException("The handler cancelled its own call", e).printStackTrace()
                Response(Status.InternalServerError)
            } catch (e: Throwable) {
                e.printStackTrace()
                Response(Status.InternalServerError)
            }
            responseOut.send(response)
            input.drain()
        } finally {
            input.close()
        }
    }
}

private class Input(val request: Types.IncomingRequest) {
    private var body: Types.IncomingBody? = null
    private var stream: Streams.InputStream? = null
    private var closed = false
    private var collected = false
    private var exhausted = false

    // RFC 9112, 9.6. Discarding an upload immediately can reset the connection
    // before an early response reaches its caller. Bound the work after sending.
    suspend fun drain() {
        val input = stream ?: return
        if (exhausted) return
        try {
            withTimeoutOrNull(250) {
                var left = BUFFER
                while (left > 0) {
                    val chunk = input.next(minOf(16384, left)) ?: break
                    left -= chunk.size
                }
            }
        } catch (e: ComponentException) {
            if (!e.releaseStreamError()) throw e
        }
    }

    fun close() {
        closed = true
        stream?.close()
        body?.close()
        request.close()
    }

    private fun streamed(input: Streams.InputStream, length: Long?): Content {
        // An unframed request may be empty. Probe once without waiting for an upload.
        val first = input.readNow(16384) ?: return Content.Empty.also { exhausted = true }
        return Content(flow {
            if (closed) throw StreamOver("The request has ended")
            if (collected) throw StreamConsumed()
            collected = true
            var bytes = first
            while (true) {
                if (bytes.isNotEmpty()) emit(ByteString(ByteArray(bytes.size) { bytes[it].toByte() }))
                bytes = input.next(16384) ?: break
            }
            exhausted = true
        }, length)
    }

    suspend fun exchange(handler: HttpHandler, buffer: (Request) -> Boolean): Response {
        val bad = Response(Status.BadRequest)
        val scheme = when (request.scheme()) {
            Types.Scheme.Http -> Scheme.Http
            Types.Scheme.Https -> Scheme.Https
            else -> return bad
        }
        val origin = originOrNull(scheme, request.authority() ?: return bad) ?: return bad
        val fields = request.headers().use { it.toHeaders() }
        val target = request.pathWithQuery() ?: return bad
        val head = requestOrNull(request.method().http(), target, fields, origin = origin) ?: return bad
        val incoming = request.consume().getOrThrow().also { body = it }
        val input = incoming.stream().getOrThrow().also { stream = it }
        val content = if (buffer(head)) {
            input.readBounded(BUFFER)?.also { exhausted = true } ?: return Response(Status.ContentTooLarge)
        } else streamed(input, fields["Content-Length"]?.toLongOrNull())
        val response = handler(head.copy(body = content))
        // RFC 9110, 9.3.2 and 15.2, 15.3.5, 15.3.6, 15.4.5.
        check(response.status.code >= 200) { "A 1xx response cannot be final" }
        return if (head.method == Method.HEAD || response.status.code in [204, 205, 304])
            response.copy(body = Content.Empty) else response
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

private suspend fun Types.ResponseOutparam.send(response: Response) {
    val length = if (response.status == Status.ResetContent) 0L else response.body.sizeOrNull()
    val fields = try {
        response.headers.toFields(length)
    } catch (e: ComponentException) {
        // The host rejected an outgoing header before we committed the status.
        e.printStackTrace()
        send(Response(Status.InternalServerError))
        return
    }
    val outgoing = Types.OutgoingResponse(fields)
    outgoing.setStatusCode(response.status.code.toUShort()).getOrThrow()
    val body = outgoing.body().getOrThrow()
    Types.ResponseOutparam.set(this, Result.success(outgoing))
    try {
        body.send(response.body, "response")
    } catch (e: Throwable) {
        body.close()
        // Headers are committed. A disconnected peer ends collection here.
        if (e !is ComponentException || !e.releaseStreamError()) e.printStackTrace()
        return
    }
    Types.OutgoingBody.finish(body, null).onFailure { it.printStackTrace() }
}
