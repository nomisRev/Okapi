@file:OptIn(ExperimentalWasmJsInterop::class, DelicateCoroutinesApi::class)

import http.Endpoint
import http.HttpHandler
import http.Precompressed
import http.staticFiles
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import http.brotli
import http.compression
import http.gzip
import http.with
import http.zstd
import http.ServerSentEvent
import http.div
import http.Method.GET
import http.Method.POST
import http.stream
import http.lines
import http.client
import http.fetch.fetchClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.flow.onCompletion
import http.Path
import http.Status
import http.case
import http.fetch.fetchHandler
import http.json
import http.ok
import http.routes
import http.server
import http.serverSentEvents
import http.text
import http.webSocket
import kotlin.js.Promise
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.serialization.Serializable

@Serializable
data class User(val id: Int, val name: String)

@Serializable
data class NotFound(val what: String)

val health = Endpoint(GET, "health", ok(text()))

val user = Endpoint(GET, "users" / Path.int("id"), ok(json<User>()), case(Status.NotFound, json<NotFound>()))

// Probes of what a Worker does to an exchange: an upload read as it arrives, a response sent as it is made,
// a handler that waits, and one that calls another service while other requests wait.
val count = Endpoint(POST, "count", ok(json<Long>())) { stream() }

val ticks = Endpoint(GET, "ticks" / Path.int("n"), ok(json.lines<Int>()))
val events = Endpoint(GET, "events", ok(json.serverSentEvents<Int>()))

val slow = Endpoint(GET, "slow" / Path.int("ms"), ok(text()))

val proxy = Endpoint(GET, "proxy" / Path.int("ms"), ok(text()))

private val self = fetchClient("http://127.0.0.1:8799")

private val users = mapOf(1 to User(1, "Ada"), 2 to User(2, "Grace"))

private val api = routes(
    health.server { "up" },
    user.server { id -> users[id] ?: raise(NotFound("user $id")) },
    count.server { bytes -> bytes.fold(0L) { size, chunk -> size + chunk.size } },
    ticks.server { n -> flow { repeat(n) { delay(50); emit(it) } }.onCompletion { println("ticks ended: ${it ?: "all sent"}") } },
    events.server { flow { repeat(3) { emit(ServerSentEvent(it, "tick", "$it")); delay(50) } } },
    slow.server { ms -> delay(ms.toLong()); "slept $ms" },
    proxy.server { ms -> "via " + slow.client(self)(ms) },
)

// The browser uses this module too. Only the Worker needs these encoders.
private val compressed by lazy { api.with(compression(brotli(), zstd(), gzip())) }

// A pre-built Brotli representation of "up". No encoder runs on this path.
private val assets = api.with(staticFiles(["assets"], mapOf(
    ["health.txt"] to "up".encodeToByteString(),
    ["health.txt.br"] to ByteString(-117, 0, -128, 117, 112, 3),
), Precompressed("v1")))

private val app: HttpHandler = { request ->
    if (request.path == ["echo"]) webSocket {
        while (true) send(receive() ?: break)
    } else if (request.path == ["health"]) compressed(request) else assets(request)
}

private val handle = fetchHandler(GlobalScope, app)

/** What the Worker's `fetch` calls: a `Request` in, a promise of a `Response` out. */
@JsExport
fun serve(request: JsAny): Promise<JsAny?> = handle(request)

// The same routes on the dispatcher of probes.kt.
private val handleSameTurn = fetchHandler(CoroutineScope(SameTurn), app)

@JsExport
fun serveSameTurn(request: JsAny): Promise<JsAny?> = handleSameTurn(request)

@JsExport
fun serveOfRequest(request: JsAny, keep: Int): Promise<JsAny?> = ofRequest(app, request, keep)

fun main() {}
