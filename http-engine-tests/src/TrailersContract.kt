package http.engine

import http.*
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.time.Duration.Companion.seconds
import kotlinx.io.bytestring.encodeToByteString

/** Engines that expose response trailers. Runs over HTTP/1.1 and HTTP/2. */
abstract class TrailersContract : HttpContract() {
    protected open val exposesAnnouncement: Boolean = true
    abstract suspend fun <A> served(handler: HttpHandler, context: CoroutineContext = EmptyCoroutineContext, block: suspend (HttpClient) -> A): A

    @Test
    fun `forwarding unavailable trailers still sends the ordinary response`() = live {
        served({ Response(Status.Ok, body = Content("hello"), trailers = Trailers.Unavailable) },
            context = CoroutineExceptionHandler { _, _ -> }) { client ->
            val response = client(Request(Method.GET, ["download"]))
            assertEquals("hello", response.body.decodeToString())
            assertEquals("5", response.headers["Content-Length"])
            assertEquals(Headers.Empty, response.trailers.await())
        }
    }

    @Test
    fun `forwarding an empty capture retains ordinary response framing`() = live {
        val upstream = HttpClient { Response(Status.Ok, body = Content("hello"), trailers = Trailers.received { Headers.Empty }) }
        served({ upstream(it) }) { client ->
            val response = client(Request(Method.GET, ["download"]))
            assertEquals("hello", response.body.decodeToString())
            assertEquals("5", response.headers["Content-Length"])
            assertEquals(Headers.Empty, response.trailers.await())
        }
    }

    @Test
    fun `removing trailers removes the forwarded announcement`() = live {
        served({ Response(Status.Ok, headers = ["Trailer" to "X-Old"], body = Content("hello")) }) { client ->
            val response = client(Request(Method.GET, ["download"]))
            assertEquals(null, response.headers["Trailer"])
            assertEquals(Headers.Empty, response.trailers.await())
        }
    }

    @Test
    fun `trailers follow streamed bytes and remain separate from initial headers`() = live {
        val proceed = CompletableDeferred<Unit>()
        var produced = 0
        served({
            Response(Status.Ok, body = Content(flow {
                emit("hello".encodeToByteString())
                proceed.await()
                emit(" world".encodeToByteString())
                produced = 11
            }), trailers = [
                "X-Bytes" to { yield(); produced.toString() },
                "X-Part" to { "first" },
                "X-Part" to { "second" },
            ])
        }) { client ->
            val saved = client.exchange(Request(Method.GET, ["download"])) { response ->
                assertEquals(if (exposesAnnouncement) "X-Bytes, X-Part, X-Part" else null, response.headers["Trailer"])
                assertEquals(null, response.headers["X-Bytes"])
                val waiting = async(start = CoroutineStart.UNDISPATCHED) { response.trailers.await() }
                assertFalse(waiting.isCompleted)
                proceed.complete(Unit)
                assertEquals("hello world", response.body.decodeToString())
                val fields = waiting.await()
                assertEquals("11", fields["X-Bytes"])
                assertEquals(["first", "second"], fields.all("X-Part"))
                response.trailers
            }
            assertEquals("11", saved.await()["X-Bytes"])
        }
    }

    @Test
    fun `empty and whole bodies can have trailers and the next response stays clean`() = live {
        served({ request ->
            if (request.path == ["next"]) Response(Status.Ok, body = Content("next"))
            else Response(Status.Ok, body = if (request.path == ["empty"]) Content.Empty else Content("hello"),
                trailers = ["X-End" to { "yes" }])
        }) { client ->
            for (path in ["empty", "whole"]) {
                val response = client(Request(Method.GET, [path]))
                assertEquals(if (path == "empty") "" else "hello", response.body.decodeToString())
                repeat(2) { assertEquals("yes", response.trailers.await()["X-End"]) }
                val next = client(Request(Method.GET, ["next"]))
                assertEquals("next", next.body.decodeToString())
                assertEquals(Headers.Empty, next.trailers.await())
            }
        }
    }

    @Test
    fun `a known stream length still permits trailers`() = live {
        served({ Response(Status.Ok, body = Content(flow { emit("hello".encodeToByteString()) }, 5L),
            trailers = ["X-End" to { "yes" }]) }) { client ->
            val response = client(Request(Method.GET, ["download"]))
            assertEquals(null, response.headers["Content-Length"])
            assertEquals("hello", response.body.decodeToString())
            assertEquals("yes", response.trailers.await()["X-End"])
        }
    }

    @Test
    fun `HEAD and bodiless statuses do not evaluate trailers`() = live {
        served({ request -> Response(Status(request.path.single().toInt()), body = Content("hello"),
            trailers = ["X-End" to { error("must not run") }]) }) { client ->
            for (status in [200, 204, 205, 304]) {
                val response = client(Request(if (status == 200) Method.HEAD else Method.GET, [status.toString()]))
                assertEquals(status, response.status.code)
                assertEquals(null, response.headers["Trailer"])
                assertEquals(Headers.Empty, response.trailers.await())
            }
        }
    }

    @Test
    fun `a trailer producer failure fails the response`() = live {
        served({ Response(Status.Ok, body = Content(flow { emit("hello".encodeToByteString()) }),
            trailers = ["X-End" to { error("trailer failed") }]) },
            context = CoroutineExceptionHandler { _, _ -> }) { client ->
            assertFailsWith<ConnectionFailed> { client(Request(Method.GET, ["download"])) }
        }
    }

    @Test
    fun `a suspended trailer producer ends when the reader leaves`() = live {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        served({ Response(Status.Ok, body = Content("hello"), trailers = ["X-End" to {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }]) }) { client ->
            client.exchange(Request(Method.GET, ["download"])) { started.await() }
            withTimeout(5.seconds) { stopped.await() }
        }
    }
}
