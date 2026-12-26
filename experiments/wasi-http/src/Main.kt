package impl

import bindings.Environment
import bindings.IncomingHandler
import http.*
import http.wasi.wasiClient
import http.wasi.wasiHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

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

// Only this demo restricts its upstream to a host-configured loopback port.
private val upstream by lazy {
    val port = Environment.getEnvironment().toMap()["UPSTREAM_PORT"]?.toIntOrNull()
    if (port == null || port !in 1..65535) null else wasiClient(Origin("http://127.0.0.1:$port"))
}

private suspend fun serve(request: Request): Response {
    if (request.path == ["empty"] && request.method == Method.GET)
        return Response(if (request.body === Content.Empty) Status.NoContent else Status.BadRequest)
    if ((request.path == ["proxy"] || request.path == ["relay"]) && upstream == null)
        return Response(Status.ServiceUnavailable)
    return try {
        withTimeoutOrNull(2000) { app(request) } ?: Response(Status.GatewayTimeout)
    } catch (e: ConnectionFailed) {
        Response(Status.BadGateway)
    }
}

object IncomingHandlerImpl : IncomingHandler by wasiHandler(
    ::serve, bufferRequest = { it.path != ["stream"] && it.path != ["empty"] },
)
