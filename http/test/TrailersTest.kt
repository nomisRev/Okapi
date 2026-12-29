package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.io.bytestring.encodeToByteString

class TrailersTest {
    private val request = Request(Method.GET, ["download"])

    @Test
    fun `literal names are immediate and suspending values are deferred in order`() = runTest {
        var calls = 0
        val trailers: Trailers = [
            "X-Part" to { yield(); (++calls).toString() },
            "x-part" to { yield(); (++calls).toString() },
        ]
        assertEquals(["X-Part", "x-part"], trailers.names)
        assertEquals(0, calls)
        assertEquals(["1", "2"], trailers.await().all("X-Part"))
        assertEquals(2, calls)
    }

    @Test
    fun `a whole response captures trailers once after the body`() = runTest {
        var bytes = 0
        var calls = 0
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow {
                emit("hello".encodeToByteString())
                bytes = 5
            }), trailers = ["X-Bytes" to { calls++; bytes.toString() }])
        }
        val response = client(request)
        assertEquals("hello", response.body.decodeToString())
        repeat(2) { assertEquals("5", response.trailers.await()["X-Bytes"]) }
        assertEquals(1, calls)
        assertEquals(null, response.headers["X-Bytes"])
    }

    @Test
    fun `a trailer reader waits while another coroutine consumes the body`() = runTest {
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow { emit("hello".encodeToByteString()) }),
                trailers = ["X-Done" to { "yes" }])
        }
        val captured = client.exchange(request) { response ->
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { response.trailers.await() }
            assertFalse(waiting.isCompleted)
            response.body.toByteString()
            assertEquals("yes", waiting.await()["X-Done"])
            response.trailers
        }
        assertEquals("yes", captured.await()["X-Done"])
    }

    @Test
    fun `cancelling a trailer reader does not cancel body consumption`() = runTest {
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow { emit("hello".encodeToByteString()) }),
                trailers = ["X-Done" to { "yes" }])
        }
        client.exchange(request) { response ->
            val waiting = async(start = CoroutineStart.UNDISPATCHED) { response.trailers.await() }
            waiting.cancelAndJoin()
            assertEquals("hello", response.body.decodeToString())
            assertEquals("yes", response.trailers.await()["X-Done"])
        }
    }

    @Test
    fun `unread trailers expire with the exchange and release an outside waiter`() = runTest {
        var calls = 0
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow { awaitCancellation() }),
                trailers = ["X-Done" to { calls++; "yes" }])
        }
        val offered = CompletableDeferred<Trailers>()
        val waiting = async {
            val trailers = offered.await()
            assertFailsWith<StreamOver> { trailers.await() }
        }
        val captured = client.exchange(request) { response ->
            offered.complete(response.trailers)
            yield()
            response.trailers
        }
        waiting.await()
        assertFailsWith<StreamOver> { captured.await() }
        assertEquals(0, calls)
    }

    @Test
    fun `body failure fails trailer readers without evaluating producers`() = runTest {
        val failure = IllegalStateException("body failed")
        var calls = 0
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow { throw failure }),
                trailers = ["X-Done" to { calls++; "yes" }])
        }
        client.exchange(request) { response ->
            assertEquals(failure.message, assertFailsWith<IllegalStateException> { response.body.toByteString() }.message)
            assertEquals(failure.message, assertFailsWith<IllegalStateException> { response.trailers.await() }.message)
        }
        assertEquals(0, calls)
    }

    @Test
    fun `producer failure fails the whole response`() = runTest {
        val failure = IllegalStateException("trailers failed")
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow { emit("hello".encodeToByteString()) }),
                trailers = ["X-Done" to { throw failure }])
        }
        assertEquals(failure.message, assertFailsWith<IllegalStateException> { client(request) }.message)
    }

    @Test
    fun `unsupported trailers do not prevent reading a whole body`() = runTest {
        val client = HttpClient { Response(Status.Ok, body = Content("hello"), trailers = Trailers.Unavailable) }
        val response = client(request)
        assertEquals("hello", response.body.decodeToString())
        assertFailsWith<UnsupportedOperationException> { response.trailers.await() }
        assertEquals(Headers.Empty, Trailers.Empty.await())
    }

    @Test
    fun `HEAD suppresses trailer producers`() = runTest {
        val client = HttpClient {
            Response(Status.Ok, body = Content("hello"), trailers = ["X-Done" to { error("not sent") }])
        }
        assertEquals(Headers.Empty, client(Request(Method.HEAD, ["download"])).trailers.await())
    }

    @Test
    fun `cancelling body consumption releases a pending trailer reader`() = runTest {
        val started = CompletableDeferred<Unit>()
        val offered = CompletableDeferred<Trailers>()
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow {
                started.complete(Unit)
                awaitCancellation()
            }), trailers = ["X-End" to { error("not reached") }])
        }
        val call = launch {
            client.exchange(request) { response ->
                offered.complete(response.trailers)
                response.body.toByteString()
            }
        }
        val trailers = offered.await()
        val waiting = async {
            assertFailsWith<CancellationException> { trailers.await() }
        }
        started.await()
        call.cancelAndJoin()
        waiting.await()
    }

    @Test
    fun `a forwarded response retains its trailers through a copy`() = runTest {
        var produced = 0
        val upstream = HttpClient {
            Response(Status.Ok, body = Content(flow {
                emit("hello".encodeToByteString())
                produced++
            }), trailers = ["X-End" to { produced.toString() }])
        }
        // The upstream exchange owns the source until the downstream has consumed it.
        upstream.exchange(request) { source ->
            val downstream = HttpClient { source.copy(headers = ["X-Proxy" to "yes"]) }
            val response = downstream(request)
            assertEquals("hello", response.body.decodeToString())
            assertEquals("yes", response.headers["X-Proxy"])
            assertEquals("1", response.trailers.await()["X-End"])
        }
    }
}
