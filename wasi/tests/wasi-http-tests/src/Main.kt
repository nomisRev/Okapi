package impl

import bindings.Environment
import http.*
import http.engine.BytesContract
import http.engine.EndpointsContract
import http.engine.HttpContract
import http.engine.SocketContract
import http.wasi.wasiClient
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.serialization.json.*

// Wasmtime creates a fresh instance for each request. Run the same case at both
// ends. On the server stop at served() to obtain its handler. On the client run
// the assertions against that handler across an actual HTTP connection.
private class Serve(val handler: HttpHandler) : Exception()

// Keep late writes from a previous stream out of the next case's count,
// even when the hosts share a preopened directory for the whole suite.
private class SharedProgress(name: String) : HttpContract.Progress {
    private val file = Path("/contract/$name.progress")
    override fun advance() {
        SystemFileSystem.sink(file, append = true).buffered().use { it.writeByte(1) }
    }
    override val count: Int get() = SystemFileSystem.metadataOrNull(file)?.size?.toInt() ?: 0
    override suspend fun await() {
        withTimeout(10000) { while (count == 0) delay(5) }
    }
}

private class Contracts(private val client: HttpClient?) {
    private lateinit var active: String
    private lateinit var body: suspend CoroutineScope.() -> Unit

    private val engine = object : SocketContract() {
        override fun progress(): Progress = SharedProgress(active)
        override fun live(block: suspend CoroutineScope.() -> Unit) { body = block }
        override suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A {
            val port = Environment.getEnvironment().toMap().getValue("CLOSED_PORT").toInt()
            return block(wasiClient(Origin("http://127.0.0.1:$port")))
        }
        override suspend fun <A> served(handler: HttpHandler, context: CoroutineContext, block: suspend (HttpClient) -> A): A {
            check(context == EmptyCoroutineContext)
            return block(client ?: throw Serve(handler))
        }

        fun shortEcho() = live { served(duplexHandler, block = ::shortResponse) }
        fun lifetime() = live { served(duplexHandler, block = ::uploadLifetime) }
    }

    private val endpoints = object : EndpointsContract() {
        override fun progress(): Progress = SharedProgress(active)
        override fun live(block: suspend CoroutineScope.() -> Unit) { body = block }
        override suspend fun <A> served(handler: HttpHandler, block: suspend (HttpClient) -> A): A =
            block(client ?: throw Serve(handler))
    }

    // Each case uses at most one served() handler.
    val cases = mapOf(
        "response" to engine::`a response arrives as it was sent`,
        "statuses" to engine::`a response with awkward parts arrives as it was sent`,
        "methods" to engine::`every method arrives and a response to HEAD has no body`,
        "form" to engine::`a form keeps its text separate from the query of the same name`,
        "megabytes" to engine::`a body of megabytes arrives whole in both directions`,
        "length" to engine::`a stream of a request that is not as long as it says fails the call`,
        "empty" to engine::`an empty body on a GET or a HEAD is no body`,
        "reset" to engine::`a response of 205 has no content whatever the handler answered`,
        "context" to engine::`a context that a handler sets covers its call and not the stream of its response`,
        "caller" to engine::`the stream of a request is read in the context of its call`,
        "bounded" to engine::`a body of at most 64 KiB whose length is said arrives whole`,
        "once" to engine::`a streamed body is collected once`,
        "bodiless" to engine::`a response of 204 or 304 has no body whatever the handler answered`,
        "whole" to engine::`a response that is asked for whole is read to its end`,
        "parallel" to engine::`requests at the same time are each answered`,
        "stream" to engine::`a stream is sent as it is produced`,
        "events" to engine::`events arrive before the next event is produced`,
        "stop-events" to engine::`leaving an event stream cancels its producer`,
        "stop-stream" to engine::`a stream that its reader leaves is stopped`,
        "pressure" to engine::`a reader that waits holds the writer back`,
        "nobody" to engine::`nobody who listens is a connection that failed`,
        "multipart" to engine::`a multipart file is read before its producer finishes`,
        "slow" to engine::`a request that is sent slowly is echoed whole`,
        "duplex" to engine::`a request goes on as its response is read`,
        "short-duplex" to engine::shortEcho,
        "upload-lifetime" to engine::lifetime,
        "fails-before" to engine::`a request whose stream fails before its response fails the call with its exception`,
        "fails-after" to engine::`a request whose stream fails after its response began fails the response with its exception`,
        "rename" to endpoints::`the client of the server of a function is that function`,
        "lists" to endpoints::`a query and a header that is a list arrive as they were given`,
        "routing" to endpoints::`a HEAD is answered by the route of a GET without a body and a DELETE by 405`,
        "query" to endpoints::`a request of QUERY carries a body in both directions`,
        "values" to endpoints::`a stream of values arrives while it is produced`,
        "upload" to endpoints::`a stream of bytes is an upload`,
        "security" to endpoints::`a secured endpoint lets in who its authentication lets in`,
        "limit" to endpoints::`a body over its limit is refused and the server goes on`,
        "errors" to endpoints::`a request that cannot be read is told why`,
    )

    suspend fun run(name: String) {
        active = name
        cases.getValue(name)()
        coroutineScope(body)
    }
}

private fun catalog(): String = buildJsonObject {
    put("tests", buildJsonArray { Contracts(null).cases.keys.forEach { add(it) } })
    put("bytes", buildJsonObject {
        for ([name, request] in BytesContract.cases) {
            put(name, buildJsonArray { add(request); add(BytesContract.expected.getValue(name)) })
        }
    })
}.toString()

internal val suite: HttpHandler = { request ->
    val environment = Environment.getEnvironment().toMap()
    // Both wash hosts read the same selection once per request. Leave the
    // actual HTTP requests between the client and server untouched.
    val name = when (val contract = environment["CONTRACT"]) {
        "@file" -> SystemFileSystem.source(Path("/contract/case")).buffered().use { it.readString() }
        else -> contract
    }
    val port = environment["SERVER_PORT"]?.toInt()
    when {
        name == null -> Response(Status.Ok, body = Content(catalog()))
        name == "bytes" -> Response(Status.Ok, body = Content(BytesContract.observed(request)))
        port == null -> {
            val handler = try {
                Contracts(null).run(name)
                error("No server for $name")
            } catch (e: Serve) {
                e.handler
            }
            handler(request)
        }
        else -> {
            val client = wasiClient(Origin("http://127.0.0.1:$port"), maxBodyBytes = 8 * 1024 * 1024)
            try {
                withTimeout(30000) { Contracts(client).run(name) }
                Response(Status.Ok, body = Content("passed $name"))
            } catch (failure: Throwable) {
                Response(Status.InternalServerError, body = Content("$name: $failure"))
            }
        }
    }
}
