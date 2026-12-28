package http

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import arrow.core.raise.withError
import http.Method.GET
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.Serializable

/**
 * An engine for these tests. Every body comes over it as a stream that holds a connection, as on a network,
 * and the connection is given back when the collection of the stream ends, in any way. That is all it does: it has no timer.
 */
private class Network(private val server: HttpHandler) {
    /** The connections that a response still holds, and the responses that were opened. */
    var held = 0
    var opened = 0

    val handler: HttpHandler = { request ->
        val response = server(request)
        if (response.body == Content.Empty) response else {
            val chunks = response.body.chunks()
            opened++
            held++
            var collected = false
            response.copy(body = Content(flow {
                check(!collected) { "A streamed body is collected once." }
                collected = true
                try {
                    emitAll(chunks)
                } finally {
                    held--
                }
            }))
        }
    }
}

class ClientTest {
    @Test
    fun `a client in memory sends no body to a HEAD nor with 204 or 304 as an engine does`() = runTest {
        val body = Content("a body")
        val http = HttpClient { request -> Response(if (request.path == ["none"]) Status.NoContent else Status.Ok, ["X-Kept" to "yes"], body) }
        val head = http(Request(Method.HEAD, ["x"]))
        assertEquals(Status.Ok, head.status)
        assertEquals("yes", head.headers["X-Kept"])
        assertEquals(Content.Empty, head.body)
        assertEquals(Content.Empty, http(Request(GET, ["none"])).body)
        assertEquals("a body", http(Request(GET, ["x"])).body.decodeToString())
    }

    @Serializable
    data class TooMany(val retryAfter: Int)

    private val tooMany = case(Status.TooManyRequests, json<TooMany>())

    private val greet = Endpoint(GET, "hello" / Path.string("name"), ok(json<String>()), tooMany) { name -> name }

    // The numbers from zero, one on a line.
    private val count = Endpoint(GET, "count" / Path.int("upTo"), ok(json.lines<Int>()), tooMany) { upTo -> upTo }

    // One number, and then nothing for as long as somebody listens.
    private val watch = Endpoint(GET, "watch", ok(json.lines<Int>()))

    // A file: its name in a header, and its bytes as they come.
    private val download = Endpoint(GET, "files" / Path.string("name"), ok(Parts.Pair(Header.string("X-Name"), stream()))) { name -> name }

    private val network = Network(
        routes(
            greet.server { name -> "Hello, $name" },
            count.server { upTo -> if (upTo < 0) raise(TooMany(1)) else flow { repeat(upTo) { emit(it) } } },
            watch.server {
                flow {
                    emit(1)
                    awaitCancellation()
                }
            },
            download.server { name -> name to flowOf("ab".encodeToByteString(), "cd".encodeToByteString()) },
        ),
    )

    private val client = HttpClient(network.handler)

    private val over = "This stream was given to a block, and that block is over. The stream of a response is read inside its block."

    @Test
    fun `a response that is whole is here when the call returns`() = runTest {
        val hello = greet.client(client)
        val answer: Either<TooMany, String> = either { hello("Ada") }
        assertEquals(Either.Right("Hello, Ada") to 0, answer to network.held)

        // Without an endpoint too. A body that arrives as a stream is whole as well when it is asked for like this.
        assertEquals(Content("0\n1\n2\n") to 0, client(Request(GET, ["count", "3"])).body to network.held)
    }

    @Test
    fun `a whole response waits for the children of the handler`() = runTest {
        val release = CompletableDeferred<Unit>()
        var finished = false
        val client = HttpClient {
            CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
                release.await()
                finished = true
            }
            Response(Status.Ok, body = Content("ok"))
        }
        val call = async(start = CoroutineStart.UNDISPATCHED) {
            client(Request(GET, ["x"]))
            finished
        }
        val early = call.isCompleted
        release.complete(Unit)
        assertEquals(false to true, early to call.await())
    }

    @Test
    fun `a handler cancelling a whole call stops the upload and leaves the caller active`() = runTest {
        val upload = CompletableDeferred<Unit>()
        val client = HttpClient {
            callWaitsFor(upload)
            currentCoroutineContext().job.cancel()
            Response(Status.Ok, body = Content("ok"))
        }
        assertFailsWith<CancellationException> { client(Request(GET, ["x"])) }
        assertEquals(true, upload.isCancelled)
        assertEquals(true, currentCoroutineContext().job.isActive)
    }

    @Test
    fun `a stream is given to a block and is read inside it`() = runTest {
        // `Streaming<Int, TooMany, Flow<Int>>`: the compiler takes the client of a stream, because the response of `count` is a `Flow`.
        val counting = count.client(client)
        val first: Either<TooMany, List<Int>> = either { counting(1_000_000) { numbers -> numbers.take(3).toList() } }
        assertEquals(Either.Right([0, 1, 2]) to 0, first to network.held)
        // The compiler finds the error type of `either` by itself, as it does for a client that is a function.
        val inferred = either { counting(2) { numbers -> numbers.toList() } }
        val typed: Either<TooMany, List<Int>> = inferred
        assertEquals(Either.Right([0, 1]), typed)

        // Without an endpoint: the response as it arrives.
        val status = client.exchange(Request(GET, ["count", "1000000"])) { response ->
            assertIs<Content.Stream>(response.body)
            response.status to response.body.chunks().take(1).toList().size
        }
        assertEquals(Triple(Status.Ok, 1, 0), Triple(status.first, status.second, network.held))
    }

    @Test
    fun `an endpoint that cannot fail and has no input is called with the block alone`() = runTest {
        val watching = watch.client(client)
        // No `Raise` and no argument: `Streaming<Unit, Nothing, Flow<Int>>`.
        assertEquals([1] to 0, watching { numbers -> numbers.take(1).toList() } to network.held)
    }

    @Test
    fun `a block that does not read its stream gives it back when it ends`() = runTest {
        val counting = count.client(client)
        val unread: Either<TooMany, String> = either { counting(1_000_000) { "not read" } }
        assertEquals(Either.Right("not read") to 0, unread to network.held)

        // A block that fails, and one that is cancelled while it holds the stream.
        assertFailsWith<IllegalArgumentException> { either<TooMany, Unit> { counting(1_000_000) { throw IllegalArgumentException("the block failed") } } }
        assertEquals(0, network.held)
        val waiting = launch {
            val never: Either<TooMany, Nothing> = either { counting(1_000_000) { awaitCancellation() } }
            error("A block that waits for good returned $never.")
        }
        testScheduler.runCurrent()
        assertEquals(1, network.held)
        waiting.cancelAndJoin()
        assertEquals(0, network.held)
    }

    @Test
    fun `a stream that is carried out of its block is over`() = runTest {
        val counting = count.client(client)
        val carried: Either<TooMany, Flow<Int>> = either { counting(3) { numbers -> numbers } }
        val failure = assertFailsWith<IllegalStateException> { carried.getOrNull()!!.toList() }
        // It fails where the mistake is, every time, and it holds nothing while it waits to be found.
        assertEquals(over to 0, failure.message to network.held)
    }

    @Test
    fun `a collection that goes on after its block is ended with it`() = runTest {
        val watching = watch.client(client)
        val seen = ArrayList<Int>()
        val ended = CompletableDeferred<Throwable?>()
        // The block hands its stream to a coroutine that lives longer than it does.
        watching { numbers ->
            backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { ended.complete(runCatching { numbers.collect { seen += it } }.exceptionOrNull()) }
            assertEquals([1] to 1, seen to network.held)
        }
        // The server would have gone on for good. The connection is back when the call returns, and the collector is told why.
        assertEquals(0, network.held)
        val failure = ended.await()
        assertIs<IllegalStateException>(failure)
        assertEquals(over, failure.message)
    }

    @Test
    fun `a call waits for a cancelling collector to release its stream`() = runTest {
        val release = CompletableDeferred<Unit>()
        var released = false
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        release.await()
                        released = true
                    }
                }
            }))
        }
        val call = async(start = CoroutineStart.UNDISPATCHED) {
            client.exchange(Request(GET, ["x"])) { response ->
                val reader = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    response.body.toByteString()
                }
                reader.cancel()
            }
            released
        }
        testScheduler.runCurrent()
        val returned = call.isCompleted
        release.complete(Unit)
        assertEquals(false to true, returned to call.await())
    }

    @Test
    fun `an error of the endpoint is raised before the block`() = runTest {
        val counting = count.client(client)
        var called = false
        val refused: Either<TooMany, Unit> = either { counting(-1) { called = true } }
        assertEquals(Triple(Either.Left(TooMany(1)), false, 0), Triple(refused, called, network.held))
    }

    @Test
    fun `a response with a stream inside is read in a block too`() = runTest {
        // Its output is a pair, and not a `Flow`, so the type does not say that it is a stream. The endpoint does.
        val refused = assertFailsWith<IllegalStateException> { download.client(client) }
        assertEquals(
            "GET /files/{name}: a part of its response is a stream, and a stream is read in a block. Its client is `streaming(http)`, and not `client(http)`.",
            refused.message,
        )
        val downloading = download.streaming(client)
        val read = downloading("cat.png") { [name, bytes] -> "$name: ${bytes.toList().sumOf(ByteString::size)} bytes" }
        assertEquals("cat.png: 4 bytes" to 0, read to network.held)
    }

    @Test
    fun `a secured endpoint with a stream takes a block as well`() = runTest {
        val security = Security.bearer()
        val secured = count.secured(security)
        val anyone = Authentication(security, unauthenticated = { TooMany(60) }) { token -> token }
        val network = Network(routes(secured.server(anyone) { _, upTo -> flow { repeat(upTo) { emit(it) } } }))
        val counting = secured.client(HttpClient(network.handler)) { "token" }
        val numbers: Either<TooMany, List<Int>> = either { counting(1_000_000) { it.take(2).toList() } }
        assertEquals(Either.Right([0, 1]) to 0, numbers to network.held)
    }

    @Test
    fun `a middleware under a client is around a whole call and around a stream`() = runTest {
        val seen = ArrayList<String>()
        val logged: Middleware = { next -> { request -> next(request).also { seen += "/${request.path.joinToString("/")} ${it.status}" } } }
        val client = client.with(logged)
        val hello = greet.client(client)
        val counting = count.client(client)
        val answers: Pair<Either<TooMany, String>, Either<TooMany, List<Int>>> = either { hello("Ada") } to either { counting(2) { it.toList() } }
        assertEquals(Either.Right("Hello, Ada") to Either.Right([0, 1]), answers)
        assertEquals(["/hello/Ada 200", "/count/2 200"], seen)
    }

    @Test
    fun `a response that a middleware forgets is given back when its call ends`() = runTest {
        // A retry as it is written first: the response that it does not hand on is not let go of.
        var calls = 0
        val twice: Middleware = { next ->
            { request ->
                val first = next(request)
                if (calls++ == 0) next(request) else first
            }
        }
        val hello = greet.client(client.with(twice))
        val answer: Either<TooMany, String> = either { hello("Ada") }
        assertEquals(Triple(Either.Right("Hello, Ada"), 2, 0), Triple(answer, network.opened, network.held))
    }

    @Test
    fun `a middleware that calls on from a coroutine of its own is told so`() = runTest {
        // The call is in the coroutine. A coroutine that is not a child of the call has none, so nothing would end what it opens.
        val elsewhere: Middleware = { next -> { request -> CoroutineScope(Dispatchers.Unconfined).async { next(request) }.await() } }
        val failure = assertFailsWith<IllegalStateException> { client.with(elsewhere)(Request(GET, ["hello", "Ada"])) }
        assertEquals(
            "A client was called from a coroutine that is not a part of its call. " +
                "A middleware calls the handler that comes after it in the coroutine that it was called in, or in a child of it.",
            failure.message,
        )
        assertEquals(0, network.held)
    }

    @Test
    fun `a middleware that calls on after its call is over gives back what it opened`() = runTest {
        // A middleware that kept the context of its call, and calls on later: what it opens then has no call to end it.
        var later: (suspend () -> Response)? = null
        val keeping: Middleware = { next ->
            { request ->
                val call = currentCoroutineContext().minusKey(Job)
                later = { withContext(call) { next(request) } }
                next(request)
            }
        }
        client.with(keeping)(Request(GET, ["hello", "Ada"]))
        val late = later!!()
        assertEquals(2 to 0, network.opened to network.held)
        val failure = assertFailsWith<IllegalStateException> { late.body.toByteString() }
        assertEquals(over, failure.message)
    }

    @Test
    fun `a client in memory is made of the routes`() = runTest {
        // No network: the client of the server of a function is still that function.
        val memory = HttpClient(routes(count.server { upTo -> flowOf(upTo) }))
        val answer: Either<TooMany, List<Int>> = either { count.client(memory)(7) { it.toList() } }
        assertEquals(Either.Right([7]), answer)
    }

    @Test
    fun `a call returns after what its engine still sends and its block does not wait for that`() = runTest {
        val rest = CompletableDeferred<Unit>()
        val client = HttpClient { callWaitsFor(rest); Response(Status.Ok) }
        val read = CompletableDeferred<Unit>()
        val call = async { client.exchange(Request(GET, ["x"])) { read.complete(Unit); it.status } }
        read.await()
        testScheduler.runCurrent()
        assertEquals(false, call.isCompleted)
        rest.complete(Unit)
        assertEquals(Status.Ok, call.await())
    }

    @Test
    fun `what an engine still sends is cancelled with its call and fails it`() = runTest {
        val failing = CompletableDeferred<Unit>()
        assertFailsWith<IllegalStateException> { HttpClient { callWaitsFor(failing); Response(Status.Ok) }.exchange(Request(GET, ["x"])) { error("the block") } }
        assertEquals(true, failing.isCancelled)

        val cancelled = CompletableDeferred<Unit>()
        val call = launch { HttpClient { callWaitsFor(cancelled); Response(Status.Ok) }(Request(GET, ["x"])) }
        testScheduler.runCurrent()
        call.cancelAndJoin()
        assertEquals(true, cancelled.isCancelled)

        val broken = CompletableDeferred<Unit>().apply { completeExceptionally(IllegalStateException("the request")) }
        assertEquals("the request", assertFailsWith<IllegalStateException> { HttpClient { callWaitsFor(broken); Response(Status.Ok) }(Request(GET, ["x"])) }.message)
    }

    // ───────────── the call, with the client in the context ─────────────

    // What an application writes: what it needs is in its context, and its body reads as calls.
    context(_: HttpClient, _: Raise<TooMany>)
    private suspend fun greetings(vararg names: String): List<String> = names.map { greet(it) }

    @Test
    fun `an endpoint is called as it is with the client in the context`() = runTest {
        context(client) {
            // `either` finds the error type by itself, also from a call that is not its last statement.
            val inferred = either {
                val first = greet("Ada")
                "$first. ${greet("Grace")}"
            }
            val typed: Either<TooMany, String> = inferred
            assertEquals(Either.Right("Hello, Ada. Hello, Grace") to 0, typed to network.held)
            val all: Either<TooMany, List<String>> = either { greetings("Ada", "Grace") }
            assertEquals(Either.Right(["Hello, Ada", "Hello, Grace"]), all)
        }
    }

    @Test
    fun `an endpoint without an input and without errors is called with nothing`() = runTest {
        val ping = Endpoint(GET, "ping", ok(json<String>()))
        // No `Raise` in the context: there is nothing to raise.
        val answer: String = context(HttpClient(routes(ping.server { "pong" }))) { ping() }
        assertEquals("pong", answer)
    }

    @Test
    fun `an error of a call is raised in the context and a caller with errors of its own maps it`() = runTest {
        context(client) {
            var called = false
            val refused: Either<TooMany, Unit> = either { count(-1) { called = true } }
            assertEquals(Triple(Either.Left(TooMany(1)), false, 0), Triple(refused, called, network.held))
            val mine: Either<String, List<Int>> = either { withError({ e: TooMany -> "wait ${e.retryAfter}" }) { count(-1) { it.toList() } } }
            assertEquals(Either.Left("wait 1"), mine)
        }
    }

    @Test
    fun `a call with a block reads its stream inside it`() = runTest {
        context(client) {
            val first: Either<TooMany, List<Int>> = either { count(1_000_000) { numbers -> numbers.take(3).toList() } }
            assertEquals(Either.Right([0, 1, 2]) to 0, first to network.held)
            // No `Raise` and no argument.
            assertEquals([1] to 0, watch { numbers -> numbers.take(1).toList() } to network.held)
            // A stream inside a larger value is read in the block as well.
            val read = download("cat.png") { [name, bytes] -> "$name: ${bytes.toList().sumOf(ByteString::size)} bytes" }
            assertEquals("cat.png: 4 bytes" to 0, read to network.held)
            // And carried out of the block it is over, as with any client.
            val carried = watch { it }
            assertEquals(over, assertFailsWith<IllegalStateException> { carried.toList() }.message)
        }
    }

    @Test
    fun `a call without a block of a response with a stream inside is refused when it is made`() = runTest {
        // Its output is a pair, so the type does not say that it holds a stream, and the call compiles.
        val refused = assertFailsWith<IllegalStateException> { context(client) { download("cat.png") } }
        assertEquals(
            "GET /files/{name}: a part of its response is a stream, and a stream is read in a block: `endpoint(input) { response -> … }`.",
            refused.message,
        )
        assertEquals(0, network.opened)
    }
}
