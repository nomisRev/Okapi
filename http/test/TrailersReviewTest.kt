package http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.encodeToByteString

class TrailersReviewTest {
    private val request = Request(Method.GET, ["download"])

    @Test
    fun `captured empty fields are the empty trailer value`() = runTest {
        val client = HttpClient {
            Response(Status.Ok, body = Content("hello"), trailers = Trailers.received { Headers.Empty })
        }
        assertSame(Trailers.Empty, client(request).trailers)
    }

    @Test
    fun `replacing an unread body does not wait for its inherited trailers`() = runTest {
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow { awaitCancellation() }),
                trailers = Trailers.received { Headers.Empty })
        }
        val replace: Middleware = { next -> { req -> next(req).copy(body = Content("replacement")) } }
        val response = withTimeout(1.seconds) { client.with(replace)(request) }
        assertEquals("replacement", response.body.decodeToString())
        assertEquals(Headers.Empty, response.trailers.await())
    }

    @Test
    fun `replacing a body can supply new trailers`() = runTest {
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow { awaitCancellation() }),
                trailers = Trailers.received { Headers.Empty })
        }
        val replace: Middleware = { next -> { req ->
            next(req).copy(body = Content("replacement"), trailers = ["X-New" to { "yes" }])
        } }
        val response = withTimeout(1.seconds) { client.with(replace)(request) }
        assertEquals("yes", response.trailers.await()["X-New"])
    }

    @Test
    fun `an independent replacement stream does not wait for inherited trailers`() = runTest {
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow { awaitCancellation() }),
                trailers = Trailers.received { Headers.Empty })
        }
        val replace: Middleware = { next -> { req ->
            next(req).copy(body = Content(flow { emit("replacement".encodeToByteString()) }))
        } }
        val response = withTimeout(1.seconds) { client.with(replace)(request) }
        assertEquals("replacement", response.body.decodeToString())
        assertEquals(Headers.Empty, response.trailers.await())
    }

    @Test
    fun `discarding the source does not fail a replacement response`() = runTest {
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow { awaitCancellation() }),
                trailers = Trailers.received { Headers.Empty })
        }
        val replace: Middleware = { next -> { req ->
            val old = next(req)
            old.body.discard()
            old.copy(body = Content("replacement"))
        } }
        val response = withTimeout(1.seconds) { client.with(replace)(request) }
        assertEquals("replacement", response.body.decodeToString())
        assertEquals(Headers.Empty, response.trailers.await())
    }

    @Test
    fun `a wrapper that drains the source keeps its trailers`() = runTest {
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow { emit("hello".encodeToByteString()) }),
                trailers = ["X-End" to { "yes" }])
        }
        val wrap: Middleware = { next -> { req ->
            val old = next(req)
            old.copy(body = Content(flow { old.body.chunks().collect { emit(it) } }))
        } }
        val response = client.with(wrap)(request)
        assertEquals("hello", response.body.decodeToString())
        assertEquals("yes", response.trailers.await()["X-End"])
    }

    @Test
    fun `a rejected second collector cannot poison the active readers trailers`() = runTest {
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        var collected = false
        val client = HttpClient {
            Response(Status.Ok, body = Content(flow {
                if (collected) throw StreamConsumed()
                collected = true
                started.complete(Unit)
                proceed.await()
                emit("hello".encodeToByteString())
            }), trailers = ["X-End" to { "yes" }])
        }
        client.exchange(request) { response ->
            val first = async(start = CoroutineStart.UNDISPATCHED) { response.body.decodeToString() }
            started.await()
            assertFailsWith<StreamConsumed> { response.body.toByteString() }
            proceed.complete(Unit)
            assertEquals("hello", first.await())
            assertEquals("yes", response.trailers.await()["X-End"])
        }
    }
}
