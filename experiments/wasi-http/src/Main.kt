package impl

import bindings.Environment
import http.*
import http.wasi.wasiClient
import http.wasi.wasiHandler
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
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
private val duplex = Endpoint(Method.POST, "duplex", ok(stream())) { stream() }
private val firstEvent = Endpoint(Method.GET, "first", ok(text()))

private val app = routes(
    digestRoute,
    verifyRoute,
    meRoute,
    jwksRoute,
    cryptoChecks,
    proxy.server { name -> hello.client(requireNotNull(upstream))(name) },
    relay.server { data -> echo.client(requireNotNull(upstream))(data) },
    firstEvent.server {
        val events = feed.client(requireNotNull(streaming))
        events { it.first().data.toString() }
    },
    duplex.server { upload ->
        // Keep the upstream exchange open for exactly as long as we collect its response.
        channelFlow {
            pipe.client(requireNotNull(streaming))(upload) { response ->
                response.collect { send(it) }
            }
        }.buffer(0)
    },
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

// Only this demo restricts its upstreams to host-configured loopback ports.
internal fun loopback(variable: String): Origin? {
    val port = Environment.getEnvironment().toMap()[variable]?.toIntOrNull() ?: return null
    return if (port in 1..65535) Origin("http://127.0.0.1:$port") else null
}
private val origin by lazy { loopback("UPSTREAM_PORT") }
private val upstream by lazy { origin?.let { wasiClient(it, maxBodyBytes = LIMIT) } }
private val streaming by lazy { origin?.let { wasiClient(it) } }
private val remotePaths: Set<List<String>> = [["proxy"], ["relay"], ["duplex"], ["first"]]

private suspend fun serve(request: Request): Response {
    if (request.path == ["empty"] && request.method == Method.GET)
        return Response(if (request.body === Content.Empty) Status.NoContent else Status.BadRequest)
    if (request.path in remotePaths && origin == null)
        return Response(Status.ServiceUnavailable)
    return try {
        withTimeoutOrNull(2000) { app(request) } ?: Response(Status.GatewayTimeout)
    } catch (e: ConnectionFailed) {
        Response(Status.BadGateway)
    }
}

internal val handler = wasiHandler(
    ::serve, bufferRequest = { it.path != ["stream"] && it.path != ["duplex"] && it.path != ["empty"] },
)
