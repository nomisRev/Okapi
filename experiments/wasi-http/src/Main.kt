package impl

import bindings.IncomingHandler
import bindings.Streams
import bindings.Types
import bindings.runtime.ComponentException
import http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.bytestring.ByteString

internal const val LIMIT = 65536

private val hello = Endpoint(Method.GET, "hello", ok(text())) { Query.string("name") }
private val echo = Endpoint(Method.POST, "echo", ok(bytes())) { bytes().limit(LIMIT.toLong()) }

private val feed = Endpoint(Method.GET, "events", ok(json.serverSentEvents<Int>()))
private val slow = Endpoint(Method.GET, "slow", ok(text()))

private val proxy = Endpoint(Method.GET, "proxy", ok(text())) { Query.string("name") }
private val relay = Endpoint(Method.POST, "relay", ok(bytes())) { bytes().limit(LIMIT.toLong()) }
private val pipe = Endpoint(Method.POST, "stream", ok(stream())) { stream() }

private val app = routes(
    digestRoute,
    verifyRoute,
    proxy.server { name -> hello.client(requireNotNull(upstream))(name) },
    relay.server { data -> echo.client(requireNotNull(upstream))(data) },
    pipe.server { it },
    slow.server {
        val timed = withTimeoutOrNull(20) { delay(5000); "late" }
        delay(10)
        timed ?: "resumed"
    },
    feed.server {
        flow {
            emit(ServerSentEvent(1, "tick"))
            delay(350)
            emit(ServerSentEvent(2, "tick"))
        }
    },
    hello.server { "Hello, $it!" },
    echo.server { it },
)

object IncomingHandlerImpl : IncomingHandler {
    override fun handle(request: Types.IncomingRequest, responseOut: Types.ResponseOutparam) = WasiLoop().run {
        request.use { incoming ->
            val response = try {
                incoming.exchange()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ConnectionFailed) {
                Response(Status.BadGateway)
            } catch (e: ComponentException) {
                e.releaseStreamError()
                Response(Status.BadRequest)
            } catch (e: Exception) {
                Response(Status.InternalServerError)
            }
            responseOut.send(response)
        }
    }
}

private suspend fun Types.IncomingRequest.exchange(): Response {
    val bad = Response(Status.BadRequest)
    val scheme = when (scheme()) {
        Types.Scheme.Http -> Scheme.Http
        Types.Scheme.Https -> Scheme.Https
        else -> return bad
    }
    val origin = originOrNull(scheme, authority() ?: return bad) ?: return bad
    val fields = headers().use { it.toHeaders() }
    val request = requestOrNull(method().http(), pathWithQuery() ?: return bad, fields, origin = origin) ?: return bad
    if ((request.path == ["proxy"] || request.path == ["relay"]) && upstream == null)
        return Response(Status.ServiceUnavailable)
    val body = if (request.path == ["stream"] && request.method == Method.POST) {
        Content(flow {
            consume().getOrThrow().use { incoming ->
                incoming.stream().getOrThrow().use { input ->
                    while (true) {
                        val bytes = input.next(16384) ?: break
                        emit(ByteString(ByteArray(bytes.size) { bytes[it].toByte() }))
                    }
                }
            }
        })
    } else {
        consume().getOrThrow().use { incoming ->
            incoming.stream().getOrThrow().use { it.readBounded() }
        } ?: return Response(Status.ContentTooLarge)
    }
    val response = withTimeoutOrNull(2000) { app(request.copy(body = body)) } ?: return Response(Status.GatewayTimeout)
    val content = response.body
    if (content is Content.Bytes && content.bytes.size > LIMIT) return Response(Status.InternalServerError)
    // RFC 9110, 9.3.2. The router can use a GET endpoint for HEAD.
    return if (request.method == Method.HEAD) response.copy(body = Content.Empty) else response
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

// Only Closed means EOF. An empty nonblocking read means we have to wait.
private suspend fun Streams.InputStream.next(count: Int): List<UByte>? {
    while (true) {
        val chunk = read(count.toULong()).getOrElse { e ->
            if ((e as? ComponentException)?.value == Streams.StreamError.Closed) return null
            throw e
        }
        if (chunk.isNotEmpty()) return chunk
        subscribe().awaitReady()
    }
}

internal suspend fun Streams.InputStream.readBounded(): Content? {
    val bytes = ByteArray(LIMIT)
    var size = 0
    while (true) {
        val chunk = next(LIMIT - size + 1) ?: break
        if (chunk.size > LIMIT - size) return null
        for (byte in chunk) bytes[size++] = byte.toByte()
    }
    return if (size == 0) Content.Empty else Content(ByteString(bytes, 0, size))
}

internal fun ComponentException.releaseStreamError(): Boolean = when (val error = value) {
    Streams.StreamError.Closed -> true
    is Streams.StreamError.LastOperationFailed -> {
        error.value.close()
        true
    }
    else -> false
}

private suspend fun Types.ResponseOutparam.send(response: Response) {
    val outgoing = Types.OutgoingResponse(response.headers.toFields())
    outgoing.setStatusCode(response.status.code.toUShort()).getOrThrow()
    val body = outgoing.body().getOrThrow()
    Types.ResponseOutparam.set(this, Result.success(outgoing))
    try {
        body.write().getOrThrow().use { output ->
            response.body.chunks().collect { output.send(it) }
        }
    } catch (e: Throwable) {
        body.close()
        // Headers are committed. A disconnected peer ends collection here.
        if (e is ComponentException && e.releaseStreamError()) return
        throw e
    }
    Types.OutgoingBody.finish(body, null).getOrThrow()
}

// wasi:io/streams@0.2.9. A write consumes one permit. Flush each flow
// element before asking its producer for more, even on a slow connection.
internal suspend fun Streams.OutputStream.send(bytes: ByteString) {
    var offset = 0
    while (offset < bytes.size) {
        val permit = writable()
        val count = minOf(permit, (bytes.size - offset).toULong(), 16384uL).toInt()
        write(List(count) { bytes[offset + it].toUByte() }).getOrThrow()
        offset += count
    }
    flush().getOrThrow()
    writable()
}

private suspend fun Streams.OutputStream.writable(): ULong {
    while (true) {
        val capacity = checkWrite().getOrThrow()
        if (capacity > 0uL) return capacity
        subscribe().awaitReady()
    }
}
