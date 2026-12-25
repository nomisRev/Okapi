package arena

import arrow.fx.coroutines.resourceScope
import http.Certificate
import http.Content
import http.HttpHandler
import http.MediaType
import http.Middleware
import http.Operation
import http.Port
import http.Response
import http.Status
import http.around
import http.netty.nettyServer
import http.routes
import http.server
import io.netty.channel.ChannelPipeline
import io.netty.handler.codec.http.HttpContentCompressor
import java.io.File
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.io.bytestring.ByteString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The server that HttpArena measures, on the ports that it asks for. It mounts the data and the certificate. */
suspend fun main(): Unit = resourceScope {
    val app = app(Json.decodeFromString<List<Item>>(File("/data/dataset.json").readText()))
    nettyServer(app, port = Port(8080), pipeline = { compressed() })
    nettyServer(app, port = Port(8082), h2c = true)

    val chain = File("/certs/server.crt")
    if (chain.exists()) {
        val certificate = Certificate(chain.readText(), File("/certs/server.key").readText())
        nettyServer(app, port = Port(8081), tls = certificate, http2 = null)
        nettyServer(app, port = Port(8443), tls = certificate)
    }
    println("Listening on 8080, 8081, 8082 and 8443")
    awaitCancellation()
}

/** json-comp: the library has no compression of its own yet, and Netty's is one handler. */
private fun ChannelPipeline.compressed() {
    addBefore("http", "compressor", HttpContentCompressor())
}

fun app(dataset: List<Item>): HttpHandler = routes(
    baseline.server { [a, b] -> a + b },
    baselineWithBody.server { [a, b, body] -> a + b + body },
    baseline2.server { [a, b] -> a + b },
    delayed.server { ms ->
        delay(ms)
        ms
    },
    items.server { [count, multiplier] ->
        val priced = dataset.take(count).map { it.priced(multiplier) }
        PricedItems(priced, priced.size)
    },
    reorder.server { [rotation, document] -> document.reordered(rotation) },
    echo.server { it },
    parse.server { "parsed" }.around(::byMediaType),
    spec.server { "typed-http" },
    specOptions.server { "GET, HEAD, POST, OPTIONS" },
    specEcho.server { it ?: ByteString() }.around(::ofAnyType),
    specHeaders.server { "" }.around(::requestHeaders),
    specHeadersOfPost.server { "" }.around(::requestHeaders),
)

private fun Item.priced(multiplier: Long) =
    PricedItem(id, name, category, price, quantity, active, tags, rating, total = price * quantity * multiplier)

/** Every array reversed and then rotated to the right by [rotation], at every depth. */
private fun JsonElement.reordered(rotation: Long): JsonElement = when (this) {
    is JsonArray -> {
        val shift = if (isEmpty()) 0 else rotation.mod(size)
        JsonArray(List(size) { index -> this[size - 1 - (index - shift).mod(size)].reordered(rotation) })
    }
    is JsonObject -> JsonObject(mapValues { [_, value] -> value.reordered(rotation) })
    else -> this
}

/** `/parse` takes three kinds of body, and a route reads one. */
@Suppress("UNUSED_PARAMETER")
private fun byMediaType(operation: Operation): Middleware {
    val form = routes(parseForm.server { "parsed" })
    val multipart = routes(parseMultipart.server { "parsed" })
    return { json ->
        { request ->
            val type = request.headers["Content-Type"]?.takeIf { MediaType.valid(it) }?.let { MediaType(it) }
            when {
                type == null -> json(request)
                MediaType.Application.FormUrlEncoded.accepts(type) -> form(request)
                MediaType.Multipart.FormData.accepts(type) -> multipart(request)
                else -> json(request)
            }
        }
    }
}

/** `/spec` echoes a body in whatever media type it comes in, and an endpoint declares which one it reads. */
@Suppress("UNUSED_PARAMETER")
private fun ofAnyType(operation: Operation): Middleware = { next ->
    { request -> next(request.copy(headers = request.headers.without("Content-Type"))) }
}

/** `/spec/headers` answers with the header fields as they came, and an endpoint reads the ones that it names. */
@Suppress("UNUSED_PARAMETER")
private fun requestHeaders(operation: Operation): Middleware = { _ ->
    { request ->
        val lines = buildString { request.headers.forEach { name, value -> append(name).append(": ").append(value).append('\n') } }
        Response(Status.Ok, ["Content-Type" to "text/plain; charset=utf-8"], Content(lines))
    }
}
