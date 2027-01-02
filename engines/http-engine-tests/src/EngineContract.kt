package http.engine

import http.Connection
import http.ConnectionFailed
import http.LengthMismatch
import http.StreamConsumed
import http.StreamOver
import http.Content
import http.Endpoint
import http.Field
import http.MediaType
import http.Multipart
import http.Pair
import http.Parts
import http.Query
import http.Section
import http.ServerSentEvent
import http.Upload
import http.client
import http.form
import http.invoke
import http.json
import http.multipart
import http.multipartStream
import http.ok
import http.routes
import http.server
import http.serverSentEvents
import http.text
import http.Headers
import http.HttpClient
import http.HttpHandler
import http.Method
import http.Method.GET
import http.Method.DELETE
import http.Method.HEAD
import http.Method.OPTIONS
import http.Method.PATCH
import http.Method.POST
import http.Method.PUT
import http.Method.QUERY
import http.Origin
import http.Port
import http.Request
import http.Response
import http.Scheme
import http.Status
import http.chunks
import http.connection
import http.decodeToString
import http.discard
import http.toByteString
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.flowOn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.decodeToString
import kotlinx.io.bytestring.encodeToByteString

/** A dispatcher that is [inner], and that a test can tell from it. */
internal class Marked(private val inner: CoroutineDispatcher) : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = inner.dispatch(context, block)
}

/** An engine does not live in the virtual time of `runTest`: its timers and its threads are real. So is a test of it. */
internal fun live(block: suspend CoroutineScope.() -> Unit): TestResult = runTest(timeout = 90.seconds) {
    withContext(Dispatchers.Default) { withTimeout(60.seconds) { block() } }
}

/** A host such as WASI can supply its own event loop for the same tests. */
abstract class HttpContract {
    protected open fun live(block: suspend CoroutineScope.() -> Unit): TestResult = http.engine.live(block)

    /** One peer publishes progress. The other can observe it even in a different process. */
    interface Progress {
        fun advance()
        val count: Int
        suspend fun await()
    }

    protected open fun progress(): Progress = object : Progress {
        private val steps = MutableStateFlow(0)
        override fun advance() { steps.value++ }
        override val count: Int get() = steps.value
        override suspend fun await() { steps.first { it > 0 } }
    }
}

/** The values of a header, whether they came as one header each or as one header with a comma between them. */
internal fun Headers.listed(name: String): List<String> =
    all(name).flatMap { it.split(',') }.map { it.trim() }

/**
 * A name of every character of a token, and values with what a value may hold: a tab and spaces inside, a comma,
 * quotes, a colon and every visible ASCII character. None starts or ends with a space: a runtime trims it.
 */
internal val awkwardHeaders: Headers = [
    "!#$%&'*+-.^_`|~09AZaz" to "token",
    "X-Inside" to "a\tb  c",
    "X-Comma" to "a, b",
    "X-Quoted" to "\"a, b\"; c=\"d\"",
    "X-Colon" to "a: b",
    "X-Visible" to ('!'..'~').joinToString(""),
]

/** Every value of a byte. */
internal val everyByte: ByteString = ByteString(ByteArray(256) { it.toByte() })

/**
 * Responses of every class but 1xx, with statuses that have a name and some that have none (`299`, `499`, `599`),
 * each with [awkwardHeaders] and [everyByte]. `204`, `205` and `304` have no body: HTTP gives them none (RFC 9110, 15).
 * A redirect has a `Location`, and a client returns it as it is (docs/engines.md, 8.2).
 */
internal val awkwardResponses: List<Response> =
    [200, 201, 202, 203, 204, 205, 206, 226, 299, 300, 301, 302, 303, 304, 307, 308, 400, 401, 404, 405, 409, 410, 418, 422, 429, 451, 499, 500, 501, 502, 503, 504, 599]
        .map { code ->
            val headers = if (code in 300..399) awkwardHeaders + ("Location" to "/elsewhere") else awkwardHeaders
            Response(Status(code), headers, if (code == 204 || code == 205 || code == 304) Content.Empty else Content(everyByte))
        }

/**
 * Requests whose parts are hard to carry: what an engine escapes, splits, trims or decodes. Each part is one that every
 * engine must carry as it is; what an engine may change is left out, and the comments say why (docs/engines.md, 8).
 */
internal val awkwardRequests: List<Request> = [
    // Empty segments, inside and at both ends, and the path `/`.
    Request(POST, ["", "a", "", "b", ""]),
    Request(POST, ["a", "", "b", ""]),
    Request(POST, [""]),
    Request(POST, []),
    // What a path escapes: `%`, `/`, `?`, `#`, a space, a `+`, a control character, non-ASCII and a surrogate pair.
    // `.` and `..` are left out: `fetch` removes them.
    Request(GET, ["%", "%25", "/", "?", "#", "a b", "a+b", "\u0001", "é", "日本", "😀", "..."]),
    // What a query escapes, an empty name and an empty value, and names that repeat in their order.
    Request(GET, ["q"], ["" to "", "a" to "", "" to "b", "%" to "&", "a=b" to "c&d", "+" to " ", "é" to "😀", "a" to "2", "a" to "1"]),
    Request(GET, ["h"], headers = awkwardHeaders),
    // Every byte, in methods that are in the registry and in none. `GET` and `HEAD` are left out: `fetch` sends no body with them.
    Request(PUT, ["b"], body = Content(everyByte)),
    Request(QUERY, ["b"], body = Content("a\r\n\r\nb")),
    Request(Method("PURGE"), ["b"], body = Content(ByteString())),
    Request(DELETE, ["b"], body = Content("\u0000")),
]

/**
 * Ways to cut a body into chunks: one byte each, sizes that do not divide anything, empty chunks among the others, only
 * empty chunks, none at all, and one chunk just over 64 KiB, beyond the buffers of most engines.
 */
internal val awkwardCuts: List<List<ByteString>> = [
    List(256) { ByteString([it.toByte()]) },
    [1, 2, 3, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37, 41, 43, 47].map { size -> ByteString(ByteArray(size) { (it * 7 + size).toByte() }) },
    [ByteString(), "a".encodeToByteString(), ByteString(), ByteString(), "b".encodeToByteString(), ByteString()],
    [ByteString(), ByteString()],
    [],
    [bytes(65_537)],
]

internal fun bytes(size: Int, seed: Int = 0): ByteString = ByteString(ByteArray(size) { (it * 31 + seed).toByte() })

/**
 * What every engine does. An engine runs these tests on itself: it says how a handler is served and called, and that is all it says.
 * The tests do not know whether there is a network between the client and the server.
 */
abstract class EngineContract : HttpContract() {
    /**
     * Serves [handler] with the server of the engine, and gives [block] the client of the engine for that server.
     * [context] is for the server.
     */
    abstract suspend fun <A> served(handler: HttpHandler, context: CoroutineContext = EmptyCoroutineContext, block: suspend (HttpClient) -> A): A

    /**
     * The methods that the engine carries from its client to its server. Any token is a method (RFC 9110, 9.1), so by
     * default these are the methods of the registry and tokens that no registry has. An engine whose platform knows
     * only some methods overrides this and says so: Node answers 400 to a method that its parser does not know.
     * `CONNECT` and `TRACE` are left out: `fetch` refuses to send them. So is a standard method in lower case, which
     * `fetch` sends in upper case.
     */
    open val methods: List<Method> =
        [GET, HEAD, POST, PUT, PATCH, DELETE, OPTIONS, QUERY, Method("PURGE"), Method("X-ANY"), Method("!#$%&'*+-.^_`|~09AZaz"), Method("patch")]

    /** A runtime that collapses leading slashes must refuse the request before sending it. */
    open val refusesLeadingDoubleSlash: Boolean = false

    @Test
    fun `a request arrives as it was sent`() = live {
        val sent = Request(
            PUT,
            ["users", "a b", "é✓", "x/y", "100%", ""],
            ["tag" to "a", "tag" to "b&c=d", "q" to "1+1 = 2", "empty" to ""],
            ["X-Trace" to "t1", "Content-Type" to "text/plain"],
            Content("héllo"),
        )
        val seen = CompletableDeferred<Pair<Request, String>>()
        served({ request ->
            seen.complete(request to request.body.decodeToString())
            Response(Status.NoContent)
        }) { http -> assertEquals(Status.NoContent, http(sent).status) }
        val [request, body] = seen.await()
        assertEquals(sent.method, request.method)
        assertEquals(sent.path, request.path)
        assertEquals(sent.query, request.query)
        assertEquals(["t1"], request.headers.listed("x-trace"))
        assertEquals(["text/plain"], request.headers.listed("content-type"))
        assertEquals("héllo", body)
    }

    @Test
    fun `a request with awkward parts arrives as it was sent`() = live {
        val seen = Channel<Pair<Request, ByteString>>(Channel.UNLIMITED)
        served({ request ->
            seen.send(request to request.body.toByteString())
            Response(Status.NoContent)
        }) { http ->
            for (sent in awkwardRequests) {
                if (refusesLeadingDoubleSlash && sent.path.size > 1 && sent.path.first() == "") {
                    assertFailsWith<IllegalArgumentException> { http(sent) }
                    assertTrue(seen.tryReceive().isFailure)
                    continue
                }
                assertEquals(Status.NoContent, http(sent).status, "$sent")
                val [request, body] = seen.receive()
                assertEquals(sent.method, request.method, "the method of $sent")
                assertEquals(sent.path, request.path, "the path of $sent")
                assertEquals(sent.query, request.query, "the query of $sent")
                sent.headers.forEach { name, value -> assertEquals([value], request.headers.all(name), name) }
                assertEquals(sent.body.toByteString(), body, "the body of $sent")
            }
        }
    }

    @Test
    fun `a response arrives as it was sent`() = live {
        val every = ByteString(ByteArray(1024) { it.toByte() })
        served({ Response(Status.Created, ["Location" to "/users/1", "X-Trace" to "t2"], Content(every)) }) { http ->
            val response = http(Request(POST, ["users"], body = Content("{}")))
            assertEquals(Status.Created, response.status)
            assertEquals(["/users/1"], response.headers.listed("location"))
            assertEquals(["t2"], response.headers.listed("X-TRACE"))
            assertEquals(every, response.body.toByteString())
        }
    }

    /** A client that reads a tab in a header value as a space: the JDK's over HTTP/1.1 (H3 in docs/engines.md). */
    protected open val tabsBecomeSpaces: Boolean = false

    @Test
    fun `a response with awkward parts arrives as it was sent`() = live {
        served({ request -> awkwardResponses[request.path.single().toInt()] }) { http ->
            for ([i, sent] in awkwardResponses.withIndex()) {
                val response = http(Request(GET, ["$i"]))
                assertEquals(sent.status, response.status, "the status of $sent")
                sent.headers.forEach { name, value ->
                    val arrives = if (tabsBecomeSpaces) value.replace('\t', ' ') else value
                    assertEquals([arrives], response.headers.all(name), "$name of $sent")
                }
                assertEquals(sent.body.toByteString(), response.body.toByteString(), "the body of $sent")
            }
        }
    }

    @Test
    fun `every method arrives and a response to HEAD has no body`() = live {
        served({ request -> Response(Status.Ok, ["X-Method" to request.method.name], Content("a body")) }) { http ->
            for (method in methods) {
                val response = http(Request(method, ["any"]))
                assertEquals([method.name], response.headers.listed("x-method"))
                assertEquals(if (method == HEAD) "" else "a body", response.body.decodeToString(), "$method")
            }
        }
    }

    @Test
    fun `a form keeps its text separate from the query of the same name`() = live {
        val endpoint = Endpoint(POST, "draft", ok(text())) {
            Parts.Pair(Query.string("title"), form(Field.string("title").list(1, 3)))
        }
        served(routes(endpoint.server { [query, fields] -> query + "/" + fields.joinToString("/") })) { http ->
            val submit = endpoint.client(http)
            assertEquals("query/a+b & café//a=b", submit("query" to ["a+b & café", "", "a=b"]))
        }
    }

    @Test
    fun `bounded and streaming uploads carry the same binary file across engine buffers`() = live {
        val bounded = Endpoint(POST, "upload", ok(text())) {
            multipart(Parts.Pair(Field.file("file"), Field.string("title")))
        }
        val streamed = Endpoint(POST, "upload", ok(text())) { multipartStream() }
        val chunks = List(16) { bytes(16385, it) }
        val file = Upload("data.bin", MediaType.Application.OctetStream, Content(chunks.asFlow()).toByteString())
        served(routes(bounded.server { [received, title] ->
            if (received == file) title else "wrong file"
        })) { http ->
            val first = Section("file", file.filename, file.mediaType, chunks.asFlow())
            val last = Section("title", null, null, flowOf("café".encodeToByteString()))
            assertEquals("café", streamed.client(http)(Multipart(first, last)))
        }
        served(routes(streamed.server { parts ->
            parts.fold("") { result, part ->
                val data = Content(part.bytes).toByteString()
                result + if (data == file.bytes) part.filename else data.decodeToString()
            }
        })) { http ->
            assertEquals("data.bincafé", bounded.client(http)(file to "café"))
        }
    }

    @Test
    fun `a body of megabytes arrives whole in both directions`() = live {
        val large = bytes(3 * 1024 * 1024, seed = 7)
        served({ request -> Response(Status.Ok, body = Content(request.body.toByteString())) }) { http ->
            assertEquals(large, http(Request(POST, ["echo"], body = Content(large))).body.toByteString())
        }
    }

    @Test
    fun `stream integrity is independent of length and transport boundaries`() = live {
        val transfer = StreamTransfer(256 * 1024L + 13)
        served(transfer.handler) { transfer.exchange(it) }
    }

    @Test
    fun `cancelling a partial response races the producer and releases the reader`() = live {
        val races = List(8, ::StreamRace)
        served({ request -> races[request.path.last().toInt()].handler(request) }) { client ->
            for (race in races) race.exercise(client)
        }
    }

    @Test
    fun `a stream arrives in its order in both directions`() = live {
        val chunks = List(200) { bytes(1000, seed = it) }
        val all = Content(chunks.asFlow()).toByteString()
        val seen = CompletableDeferred<ByteString>()
        served({ request ->
            // A request is read before it is answered: a client sends all of it before it listens.
            seen.complete(request.body.toByteString())
            Response(Status.Ok, body = Content(chunks.asFlow()))
        }) { http ->
            assertEquals(all, http(Request(POST, ["stream"], body = Content(chunks.asFlow()))).body.toByteString())
        }
        assertEquals(all, seen.await())
    }

    @Test
    fun `a body arrives whole however it is cut in both directions`() = live {
        val seen = Channel<ByteString>(Channel.UNLIMITED)
        // The path says which cut to answer with, and whether to say its length: a length or chunked encoding.
        fun cut(i: Int, sized: Boolean): Content {
            val chunks = awkwardCuts[i]
            return Content(chunks.asFlow(), if (sized) chunks.sumOf { it.size.toLong() } else null)
        }
        served({ request ->
            seen.send(request.body.toByteString())
            val [i, sized] = request.path
            Response(Status.Ok, body = cut(i.toInt(), sized.toBoolean()))
        }) { http ->
            for (i in awkwardCuts.indices) for (sized in [false, true]) {
                val whole = Content(awkwardCuts[i].asFlow()).toByteString()
                val response = http(Request(POST, ["$i", "$sized"], body = cut(i, sized)))
                assertEquals(whole, response.body.toByteString(), "the response of cut $i, sized: $sized")
                assertEquals(whole, seen.receive(), "the request of cut $i, sized: $sized")
            }
        }
    }

    @Test
    fun `a stream is sent as it is produced`() = live {
        val read = progress()
        served({
            Response(Status.Ok, body = Content(flow {
                emit("one\n".encodeToByteString())
                // The second chunk is not made before the first one was read by the client.
                read.await()
                emit("two\n".encodeToByteString())
            }))
        }) { http ->
            var text = ""
            http.exchange(Request(GET, ["ticks"])) { response ->
                response.body.chunks().collect {
                    text += it.decodeToString()
                    if (text == "one\n") read.advance()
                }
            }
            assertEquals("one\ntwo\n", text)
        }
    }

    @Test
    fun `events arrive before the next event is produced`() = live {
        val feed = Endpoint(GET, "feed", ok(json.serverSentEvents<String>()))
        val read = progress()
        val first = ServerSentEvent("こんにちは\nworld", "update", "42", 1500)
        val app = routes(feed.server {
            flow {
                emit(first)
                read.await()
                emit(ServerSentEvent("done"))
            }
        })
        served(app) { http ->
            val seen = ArrayList<ServerSentEvent<String>>()
            val call = feed.client(http)
            call { events ->
                events.collect {
                    seen += it
                    read.advance()
                }
            }
            assertEquals([first, ServerSentEvent("done", id = "42", retryMillis = 1500)], seen)
        }
    }

    @Test
    fun `leaving an event stream cancels its producer`() = live {
        val feed = Endpoint(GET, "feed", ok(json.serverSentEvents<Int>()))
        val stopped = progress()
        val app = routes(feed.server {
            flow {
                try {
                    emit(ServerSentEvent(0))
                    awaitCancellation()
                } finally {
                    stopped.advance()
                }
            }
        })
        served(app) { http ->
            val events = feed.client(http)
            assertEquals(ServerSentEvent(0), events { it.first() })
            stopped.await()
        }
    }

    @Test
    fun `a reader that waits holds the writer back`() = live {
        val chunk = bytes(64 * 1024)
        val total = 1000
        val produced = progress()
        served({
            Response(Status.Ok, body = Content(flow {
                repeat(total) {
                    produced.advance()
                    emit(chunk)
                }
            }))
        }) { http ->
            var held = -1
            http.exchange(Request(GET, ["large"])) { response ->
                response.body.chunks().take(1).collect {
                    delay(500.milliseconds)
                    held = produced.count
                }
            }
            // 64 MB were on offer. What was produced while nobody read is what the buffers on the way hold, and no more.
            assertTrue(held in 1 until total / 2, "$held of $total chunks were produced while the reader waited")
        }
    }

    @Test
    fun `a client that goes away cancels the handler`() = live {
        val arrived = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        served({
            arrived.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }) { http ->
            coroutineScope {
                val call = launch { http(Request(GET, ["slow"])) }
                arrived.await()
                call.cancelAndJoin()
                cancelled.await()
            }
        }
    }

    @Test
    fun `a client that goes away while its body is unread cancels the handler`() = live {
        val arrived = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        served({
            // The handler does not ask for the body: the engine still sees the client go (S9).
            arrived.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }) { http ->
            coroutineScope {
                // Three bytes of the million that the request says, and then nothing.
                val body = Content(flow { emit("abc".encodeToByteString()); awaitCancellation() }, length = 1_000_000)
                val call = launch { http(Request(POST, ["slow"], body = body)) }
                arrived.await()
                call.cancelAndJoin()
                assertNotNull(withTimeoutOrNull(5.seconds) { cancelled.await() }, "The handler was not cancelled within 5 seconds")
            }
        }
    }

    @Test
    fun `a stream of a response that is not as long as it says ends the response`() = live {
        val reported = Channel<Throwable>(Channel.UNLIMITED)
        served({ request ->
            // Three bytes, where the stream says ten, or two.
            Response(Status.Ok, body = Content(flowOf("abc".encodeToByteString()), length = request.path.single().toLong()))
        }, context = CoroutineExceptionHandler { _, failure -> reported.trySend(failure) }) { http ->
            for (length in ["10", "2"]) {
                assertFailsWith<ConnectionFailed>(length) { http(Request(GET, [length])) }
                assertTrue(reported.receive() is LengthMismatch, length)
            }
        }
    }

    @Test
    fun `a stream of a request that is not as long as it says fails the call`() = live {
        served({ request -> Response(Status.Ok, body = Content(request.body.toByteString())) }) { http ->
            for (length in [10L, 2L]) {
                val body = Content(flowOf("abc".encodeToByteString()), length = length)
                assertFailsWith<LengthMismatch>("$length") { http(Request(POST, ["x"], body = body)) }
            }
        }
    }

    @Test
    fun `an empty body on a GET or a HEAD is no body`() = live {
        // One that is not empty is the engine's: Netty sends it, and `fetch` cannot (docs/engines.md, 8.2).
        served({ request -> Response(if (request.body.toByteString().size == 0) Status.NoContent else Status.BadRequest) }) { http ->
            for (method in [GET, HEAD]) assertEquals(Status.NoContent, http(Request(method, ["x"], body = Content(""))).status, "$method")
        }
    }

    @Test
    fun `a response of 205 has no content whatever the handler answered`() = live {
        served({ request ->
            // RFC 9110, 15.3.6: a server must not send content with a 205.
            val body = if (request.path.single() == "bytes") Content("a body") else Content(flowOf("a body".encodeToByteString()))
            Response(Status.ResetContent, body = body)
        }) { http ->
            for (path in ["bytes", "stream", "bytes"]) {
                val response = http(Request(GET, [path]))
                assertEquals(Status.ResetContent to "", response.status to response.body.decodeToString(), path)
            }
        }
    }

    @Test
    fun `a handler that answers 1xx is answered with 500`() = live {
        val reported = Channel<Throwable>(Channel.UNLIMITED)
        served({ Response(Status(103)) }, context = CoroutineExceptionHandler { _, failure -> reported.trySend(failure) }) { http ->
            // RFC 9110, 15.2: a 1xx is never the final response to a request.
            assertEquals(Status.InternalServerError, http(Request(GET, ["early"])).status)
            assertEquals(Status.InternalServerError, http(Request(GET, ["early"])).status)
        }
        assertTrue(reported.receive() is IllegalStateException)
    }

    @Test
    fun `a request body that is collected after its response was sent fails`() = live {
        val kept = CompletableDeferred<Pair<Content, Job>>()
        served({ request ->
            kept.complete(request.body to currentCoroutineContext()[Job]!!)
            Response(Status.NoContent)
        }, context = Dispatchers.Unconfined) { http ->
            // A stream: a length that is not said.
            val body = Content(flowOf("a body that nobody read".encodeToByteString()))
            assertEquals(Status.NoContent, http(Request(POST, ["x"], body = body)).status)
            // This handler never switches dispatchers. Unconfined keeps Netty write resumptions
            // on its event loop, so its onLoop cleanup runs inline before the exchange job ends.
            // Fetch also marks the request over before completing that job. Joining alone with
            // a Default dispatcher would leave a race with Netty's queued cleanup.
            val [left, finished] = kept.await()
            finished.join()
            // One that arrived with its head may be handed over whole (B1), and bytes stay what they are.
            if (left is Content.Stream) assertFailsWith<StreamOver> { left.toByteString() }
        }
    }

    @Test
    fun `a handler runs on the dispatcher in the context of its server`() = live {
        val dispatcher = Marked(Dispatchers.Default)
        served({ Response(Status.Ok, body = Content("${currentCoroutineContext()[ContinuationInterceptor] === dispatcher}")) }, context = dispatcher) { http ->
            assertEquals("true", http(Request(GET, ["x"])).body.decodeToString())
        }
    }

    @Test
    fun `a context that a handler sets covers its call and not the stream of its response`() = live {
        suspend fun name() = (currentCoroutineContext()[CoroutineName]?.name ?: "none").encodeToByteString()
        served({ request ->
            withContext(CoroutineName("handler")) {
                val stream = flow { emit(name()) }
                Response(Status.Ok, body = Content(if (request.path.single() == "on") stream.flowOn(CoroutineName("stream")) else stream))
            }
        }) { http ->
            assertEquals("none", http(Request(GET, ["off"])).body.decodeToString())
            assertEquals("stream", http(Request(GET, ["on"])).body.decodeToString())
        }
    }

    @Test
    fun `the stream of a request is read in the context of its call`() = live {
        // Not on a thread of the engine's: what the caller set, a dispatcher or a span or a name, holds for the code that makes its stream (B4).
        served({ request -> Response(Status.Ok, body = Content(request.body.toByteString())) }) { http ->
            val body = Content(flow { emit((currentCoroutineContext()[CoroutineName]?.name ?: "none").encodeToByteString()) })
            assertEquals("caller", withContext(CoroutineName("caller")) { http(Request(POST, ["echo"], body = body)) }.body.decodeToString())
        }
    }

    @Test
    fun `a handler that times out by itself is answered with 500`() = live {
        val reported = CompletableDeferred<Throwable>()
        served({ withTimeout(10.milliseconds) { awaitCancellation() } }, context = CoroutineExceptionHandler { _, failure -> reported.complete(failure) }) { http ->
            assertEquals(Status.InternalServerError, http(Request(GET, ["x"])).status)
        }
        val failure = reported.await()
        assertTrue(failure is IllegalStateException && failure.cause is CancellationException, "$failure")
    }

    @Test
    fun `a body of at most 64 KiB whose length is said arrives whole`() = live {
        served({ request ->
            // A request that a `fetch` hands to a function in memory, as the tests in a browser do, says no length.
            val whole = request.body is Content.Bytes || "Content-Length" !in request.headers
            Response(Status.Ok, body = if (whole) Content(bytes(64 * 1024)) else Content("a stream"))
        }) { http ->
            val whole = http.exchange(Request(POST, ["x"], body = Content(bytes(64 * 1024)))) { response -> response.body is Content.Bytes && response.body.toByteString().size == 64 * 1024 }
            assertTrue(whole)
        }
    }

    @Test
    fun `a streamed body is collected once`() = live {
        served({ request ->
            // A request that arrived with its head may be handed over whole too (B1): a client that writes it in one piece.
            val whole = request.body !is Content.Stream
            request.body.chunks().collect { }
            val again = runCatching { request.body.chunks().collect { } }.exceptionOrNull()
            Response(Status.Ok, body = Content(flowOf("${whole || again is StreamConsumed}".encodeToByteString())))
        }) { http ->
            http.exchange(Request(POST, ["x"], body = Content(flowOf("a body".encodeToByteString())))) { response ->
                val streamed = response.body is Content.Stream
                assertEquals("true", response.body.chunks().let { Content(it) }.decodeToString())
                // A body that arrived with its head may be handed over whole (B1), and that one is read as often as it is asked.
                if (streamed) assertFailsWith<StreamConsumed> { response.body.chunks().collect { } }
            }
        }
    }

    @Test
    open fun `a response of 204 or 304 has no body whatever the handler answered`() = live {
        served({ request -> Response(Status(request.path.single().toInt()), body = Content("a body")) }) { http ->
            for (code in [204, 304, 204]) {
                val response = http(Request(GET, ["$code"]))
                assertEquals(code to "", response.status.code to response.body.decodeToString())
                // A 204 has no length (RFC 9110, 8.6), and a 304 would say the length of a 200 that the engine does not know (RFC 9110, 15.4.5).
                assertEquals(null, response.headers["Content-Length"], "$code")
            }
        }
    }

    @Test
    fun `a stream that its reader leaves is stopped`() = live {
        val stopped = progress()
        served({
            Response(Status.Ok, body = Content(flow {
                try {
                    emit("tick\n".encodeToByteString())
                    awaitCancellation()
                } finally {
                    stopped.advance()
                }
            }))
        }) { http ->
            // The producer cannot finish naturally: leaving after any data must cancel it.
            http.exchange(Request(GET, ["ticks"])) { response -> response.body.chunks().first() }
            stopped.await()
        }
    }

    @Test
    fun `a stream that its block does not read is given back when the block ends`() = live {
        val stopped = CompletableDeferred<Unit>()
        served({
            Response(Status.Ok, body = Content(flow {
                try {
                    emit("tick\n".encodeToByteString())
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }))
        }) { http ->
            // Nothing is collected in the block. Nobody waits for a timer: the server sees the client go when the block ends.
            assertEquals(Status.Ok, http.exchange(Request(GET, ["ticks"])) { response -> response.status })
            stopped.await()
        }
    }

    @Test
    fun `a stream that is carried out of its block is over`() = live {
        val stopped = CompletableDeferred<Unit>()
        served({
            Response(Status.Ok, body = Content(flow {
                try {
                    emit("tick\n".encodeToByteString())
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }))
        }) { http ->
            val carried = http.exchange(Request(GET, ["ticks"])) { response -> response.body }
            // It holds no connection out here, and reading it says where the mistake is.
            stopped.await()
            val failure = assertFailsWith<StreamOver> { carried.toByteString() }
            assertEquals("This stream was given to a block, and that block is over. The stream of a response is read inside its block.", failure.message)
        }
    }

    @Test
    fun `a block that is cancelled gives its stream back`() = live {
        val stopped = CompletableDeferred<Unit>()
        served({
            Response(Status.Ok, body = Content(flow {
                try {
                    emit("tick\n".encodeToByteString())
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }))
        }) { http ->
            coroutineScope {
                val reading = CompletableDeferred<Unit>()
                val call = launch {
                    http.exchange(Request(GET, ["ticks"])) { response ->
                        reading.complete(Unit)
                        // The block has the response and waits, without reading it.
                        awaitCancellation()
                    }
                }
                reading.await()
                call.cancelAndJoin()
                stopped.await()
            }
        }
    }

    @Test
    fun `a response that is asked for whole is read to its end`() = live {
        val chunks = List(200) { bytes(1000, seed = it) }
        served({ Response(Status.Ok, body = Content(chunks.asFlow())) }) { http ->
            // The server sends it in pieces and does not say its length. The call returns when all of it is here.
            val response = http(Request(GET, ["stream"]))
            assertTrue(response.body is Content.Bytes)
            assertEquals(Content(chunks.asFlow()).toByteString(), response.body.toByteString())
        }
    }

    @Test
    fun `a streamed response that is let go of is given back at once`() = live {
        val stopped = CompletableDeferred<Unit>()
        served({
            Response(Status.Ok, body = Content(flow {
                try {
                    emit("tick\n".encodeToByteString())
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }))
        }) { http ->
            http.exchange(Request(GET, ["ticks"])) { response ->
                // Not one byte is collected, and the end of the block is not waited for: the server sees the client go when it says so.
                response.body.discard()
                stopped.await()
            }
        }
    }

    @Test
    fun `the stream of a response is collected in the coroutine that called the handler`() = live {
        val jobs = CompletableDeferred<Pair<Job?, Job?>>()
        served({
            val calling = currentCoroutineContext()[Job]
            Response(Status.Ok, body = Content(flow {
                jobs.complete(calling to currentCoroutineContext()[Job])
                emit("x".encodeToByteString())
            }))
        }) { http -> assertEquals("x", http(Request(GET, ["x"])).body.decodeToString()) }
        val [calling, collecting] = jobs.await()
        assertNotNull(calling)
        assertSame(calling, collecting)
    }

    @Test
    fun `a handler that fails is answered with 500 and the server goes on`() = live {
        val reported = CompletableDeferred<Throwable>()
        served({ request ->
            if (request.path == ["fails"]) error("the handler failed") else Response(Status.Ok, body = Content("fine"))
        }, context = CoroutineExceptionHandler { _, failure -> reported.complete(failure) }) { http ->
            val failed = http(Request(GET, ["fails"]))
            assertEquals(Status.InternalServerError, failed.status)
            assertEquals("", failed.body.decodeToString())
            assertEquals("fine", http(Request(GET, ["fine"])).body.decodeToString())
        }
        assertEquals("the handler failed", reported.await().message)
    }

    @Test
    fun `a stream that fails ends the response and the client is told`() = live {
        val reported = CompletableDeferred<Throwable>()
        served({
            Response(Status.Ok, body = Content(flow {
                emit("one\n".encodeToByteString())
                error("the stream failed")
            }))
        }, context = CoroutineExceptionHandler { _, failure -> reported.complete(failure) }) { http ->
            // The status was sent before the failure, so it cannot say it. The body that ends too soon does.
            assertFailsWith<ConnectionFailed> {
                http.exchange(Request(GET, ["ticks"])) { response ->
                    assertEquals(Status.Ok, response.status)
                    response.body.toByteString()
                }
            }
            // Asked for whole, such a response does not arrive at all.
            assertFailsWith<ConnectionFailed> { http(Request(GET, ["ticks"])) }
        }
        assertEquals("the stream failed", reported.await().message)
    }

    @Test
    fun `the headers of the framing are the engine's`() = live {
        val seen = CompletableDeferred<String>()
        served({ request ->
            seen.complete(request.body.decodeToString())
            Response(Status.Ok, ["Content-Length" to "3", "Connection" to "close", "X-Kept" to "yes"], Content("a response"))
        }) { http ->
            val response = http(Request(POST, ["x"], headers = ["Content-Length" to "1", "Host" to "elsewhere.example", "X-Kept" to "yes"], body = Content("a request")))
            assertEquals("a response", response.body.decodeToString())
            assertEquals(["yes"], response.headers.listed("x-kept"))
        }
        assertEquals("a request", seen.await())
    }

    @Test
    fun `a CR or an LF or a NUL in a header never makes another header`() = live {
        // `Headers` keeps them, and the runtime of the engine refuses them: `IllegalArgumentException` from the client, and 500
        // from the server. `fetch` trims a CR or an LF at the ends of a value instead (Fetch, "normalize"), which is no other
        // header either (H4).
        val values = ArrayList<Pair<String, String>>()
        val refused = ArrayList<Pair<String, String>>()
        for (cut in ["\r", "\n", "\r\n", "\u0000", "\r\n\r\n"]) {
            values += "X-Value" to cut + "X-Injected: 1"
            values += "X-Value" to "a$cut"
            refused += "X-Value" to "a${cut}X-Injected: 1"
            for (name in [cut + "X-Name", "X-${cut}Name", "X-Name$cut", "X-Name: a${cut}X-Injected"]) refused += name to "1"
        }
        fun clean(headers: Headers, of: String) = headers.forEach { name, value ->
            assertTrue(!Headers.sameName(name, "X-Injected"), of)
            assertTrue((name + value).none { it == '\r' || it == '\n' || it == '\u0000' }, of)
        }
        var field = values.first()
        var seen = Headers.Empty
        served({ request ->
            seen = request.headers
            Response(Status.Ok, if (request.path.single() == "response") Headers.of(field) else Headers.Empty, Content("ok"))
        }, context = CoroutineExceptionHandler { _, _ -> }) { http ->
            for (each in values + refused) {
                field = each
                val shown = "$each".map { if (it < ' ') "<${it.code}>" else "$it" }.joinToString("")
                val response = http(Request(GET, ["response"]))
                clean(response.headers, "$shown in the response")
                if (response.status != Status.InternalServerError) assertTrue(each in values, "$shown is refused by the server")
                seen = Headers.Empty
                try {
                    http(Request(GET, ["request"], headers = Headers.of(each)))
                    assertTrue(each in values, "$shown is refused by the client")
                } catch (_: IllegalArgumentException) {
                }
                clean(seen, "$shown in the request")
            }
        }
    }

    @Test
    open fun `a header value of Latin-1 arrives as it was sent`() = live {
        // Each character from U+0080 to U+00FF is one byte on the wire, as every runtime writes and reads it. A body goes
        // with the response: Node's `flushHeaders()` wrote the head as UTF-8, so `é` went out as C3 A9 (H3).
        val sent: Headers = ["X-Latin" to "café ÿ\u00A0x", "X-High" to "\u0080\u009F"]
        val seen = CompletableDeferred<Headers>()
        served({ request ->
            seen.complete(request.headers)
            Response(Status.Ok, sent, Content("ok"))
        }) { http ->
            val response = http(Request(GET, ["x"], headers = sent))
            assertEquals(Status.Ok, response.status)
            sent.forEach { name, value -> assertEquals([value], response.headers.all(name), "$name in the response") }
        }
        val request = seen.await()
        sent.forEach { name, value -> assertEquals([value], request.all(name), "$name in the request") }
    }

    @Test
    fun `a header that is sent twice arrives with both of its values`() = live {
        val seen = CompletableDeferred<List<String>>()
        served({ request ->
            seen.complete(request.headers.listed("x-tag"))
            Response(Status.Ok, ["X-Tag" to "c", "X-Tag" to "d"])
        }) { http ->
            assertEquals(["c", "d"], http(Request(GET, ["x"], headers = ["X-Tag" to "a", "X-Tag" to "b"])).headers.listed("x-tag"))
        }
        assertEquals(["a", "b"], seen.await())
    }

    @Test
    fun `requests at the same time are each answered`() = live {
        served({ request ->
            kotlinx.coroutines.yield()
            Response(Status.Ok, body = Content(request.path.last()))
        }) { http ->
            val answers = coroutineScope { (1..40).map { async { http(Request(GET, ["n", "$it"])).body.decodeToString() } }.awaitAll() }
            assertEquals((1..40).map { "$it" }, answers)
        }
    }

    @Test
    fun `a handler is told where its request was sent`() = live {
        val seen = ArrayList<Origin?>()
        served({ request ->
            seen += request.origin
            Response(Status.NoContent)
        }) { http ->
            // The first request does not say where it goes: it goes where the client was told. The second one says it.
            assertEquals(Status.NoContent, http(Request(GET, ["x"])).status)
            assertEquals(Status.NoContent, http(Request(GET, ["x"], origin = assertNotNull(seen.single()))).status)
        }
        assertEquals(2, seen.size)
        assertEquals(seen[0], seen[1])
    }
}

/** What an engine does that has a connection of its own between its client and its server. */
abstract class SocketContract : EngineContract() {
    /** The client of the engine, for an origin where nothing listens. */
    abstract suspend fun <A> toNobody(block: suspend (HttpClient) -> A): A

    /** Of the server of [served]. */
    open val scheme: Scheme = Scheme.Http

    @Test
    fun `a server refuses a job in its context`() = live {
        // S5: a server ends where its scope ends. A job in its context would be the parent of its exchanges: cancelling it would end them without
        // the grace of S2, the server would not wait for them as it stops, and one handler that fails would cancel it for all (S4).
        val refused = assertFailsWith<IllegalArgumentException> { served({ Response(Status.Ok) }, context = Job()) { } }
        assertTrue("minusKey(Job)" in refused.message.orEmpty(), refused.message)
        // What is not a job is taken: the name of a coroutine, as its dispatcher and its handler of exceptions are.
        served({ Response(Status.Ok, body = Content(currentCoroutineContext()[CoroutineName]?.name ?: "none")) }, context = CoroutineName("api")) { http ->
            assertEquals("api", http(Request(GET, ["x"])).body.decodeToString())
        }
    }

    @Test
    fun `a handler can ask who is calling`() = live {
        val seen = CompletableDeferred<Pair<Connection?, Origin?>>()
        served({ request ->
            seen.complete(connection() to request.origin)
            Response(Status.NoContent)
        }) { http -> assertEquals(Status.NoContent, http(Request(GET, ["x"])).status) }
        val [connection, origin] = seen.await()
        // The peer is the client, on a port of its own. The origin is the server, as the client named it.
        assertEquals("127.0.0.1", assertNotNull(connection).address)
        // A port is a number from 1 to 65535 by its type, so that it is one is not asked here.
        assertEquals(scheme to "127.0.0.1", assertNotNull(origin).let { it.scheme to it.host })
        assertTrue(origin.port != connection.port)
    }

    @Test
    fun `a request that says where it goes is sent there and not where its client was told`() = live {
        val seen = CompletableDeferred<Origin?>()
        served({ request ->
            seen.complete(request.origin)
            Response(Status.Ok, body = Content("here"))
        }) { http ->
            assertEquals("here", http(Request(GET, ["x"])).body.decodeToString())
            val origin = assertNotNull(seen.await())
            toNobody { elsewhere ->
                assertEquals("here", elsewhere(Request(GET, ["x"], origin = origin)).body.decodeToString())
                assertFailsWith<ConnectionFailed> { elsewhere(Request(GET, ["x"])) }
            }
        }
    }

    @Test
    fun `a connection is used again for a request after the one it was opened for`() = live {
        val ports = ArrayList<Port?>()
        served({ request ->
            ports += connection()?.port
            Response(Status.Ok, body = Content(request.body.toByteString()))
        }) { http ->
            repeat(5) { assertEquals("n$it", http(Request(POST, ["x"], body = Content("n$it"))).body.decodeToString()) }
        }
        assertEquals(5, ports.size)
        // How many connections there are is the engine's, or its runtime's: `fetch` on Node opens a second one. That there are fewer than requests is not.
        assertTrue(ports.toSet().size < ports.size, "$ports")
    }

    @Test
    fun `nobody who listens is a connection that failed`() = live {
        toNobody { http -> assertFailsWith<ConnectionFailed> { http(Request(GET, ["x"])) } }
    }

    // Full duplex (C3): a client sends its request while it reads the response, so that a server can answer with the stream
    // of the request. A browser's `fetch` does not, and has no socket of its own: these are here, and not in EngineContract.

    @Test
    fun `a multipart file is read before its producer finishes`() = live {
        val upload = Endpoint(POST, "upload", ok(text())) { multipartStream() }
        val started = progress()
        val chunk = bytes(128 * 1024)
        val file = Section("file", "large.bin", null, flow {
            emit(chunk)
            started.await()
            repeat(31) { emit(chunk) }
        })
        served(routes(upload.server { parts ->
            var size = 0L
            parts.forEachPart { part ->
                part.bytes.collect {
                    if (it.size > 0 && size == 0L) started.advance()
                    size += it.size
                }
            }
            size.toString()
        })) { http ->
            assertEquals((32 * chunk.size).toString(), upload.client(http)(Multipart(file)))
        }
    }

    @Test
    fun `a request that is sent slowly is echoed whole`() = live {
        val received = progress()
        served({ request -> Response(Status.Ok, body = Content(flow {
            request.body.chunks().collect { chunk -> received.advance(); emit(chunk) }
        })) }) { http ->
            val first = bytes(64 * 1024, seed = 1)
            val body = Content(flow { emit(first); received.await(); emit("and the rest".encodeToByteString()) })
            assertEquals(first.size + 12, http(Request(POST, ["echo"], body = body)).body.toByteString().size)
        }
    }

    @Test
    open fun `a request goes on as its response is read`() = live {
        served({ request -> Response(Status.Ok, body = Content(request.body.chunks())) }) { http ->
            // A piece of the request is sent after the one before it came back: only a client that sends and reads at once gets to the end.
            // The first is there before the call: Node's `fetch` sends nothing of a request, its head included, before its body has a chunk.
            val pieces = Channel<String>(1)
            pieces.send("0")
            val body = Content(flow { for (piece in pieces) emit(piece.encodeToByteString()) })
            val heard = http.exchange(Request(POST, ["echo"], body = body)) { response ->
                val heard = ArrayList<String>()
                response.body.chunks().collect { chunk ->
                    heard += chunk.toByteArray().decodeToString()
                    if (heard.size < 5) pieces.send("${heard.size}") else pieces.close()
                }
                heard
            }
            assertEquals(["0", "1", "2", "3", "4"], heard)
        }
    }

    // A stream of the request that fails is the caller's own failure and not the network's: the call fails with its exception,
    // and not with ConnectionFailed, which a middleware may retry. After the head of the response, the collection of the body does.

    private fun broken(beforeFailure: suspend () -> Unit = {}) = Content(flow {
        emit("first".encodeToByteString())
        beforeFailure()
        error("the stream of the request broke")
    })

    @Test
    fun `a request whose stream fails before its response fails the call with its exception`() = live {
        // The server answers when it has the whole request, which never comes.
        served({ request -> Response(Status.Ok, body = Content(request.body.toByteString())) }) { http ->
            val failure = assertFailsWith<IllegalStateException> { http(Request(POST, ["whole"], body = broken())) }
            assertEquals("the stream of the request broke", failure.message)
        }
    }

    @Test
    open fun `a request whose stream fails after its response began fails the response with its exception`() = live {
        val responseStarted = progress()
        served({ request -> Response(Status.Ok, body = Content(request.body.chunks())) }) { http ->
            val failure = assertFailsWith<IllegalStateException> {
                http.exchange(Request(POST, ["echo"], body = broken { responseStarted.await() })) { response ->
                    responseStarted.advance()
                    response.body.toByteString()
                }
            }
            assertEquals("the stream of the request broke", failure.message)
        }
    }
}
