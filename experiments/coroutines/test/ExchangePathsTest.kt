package experiment

import http.*
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.encodeToByteString

class ExchangePathsTest {
    private val request = Request(Method.GET, ["paths"])

    @Test
    fun `only the requested yield queues work and the trace unwinds after a complete read`() {
        val key = ContextKey.named<String>("paths")
        val trace = Context.root().with(key, "call").asContextElement()
        for (pause in [false, true]) {
            val loop = Loop()
            val client = HttpClient {
                Response(Status.Ok, body = Content(flow {
                    if (pause) yield()
                    assertEquals("call", Context.current().get(key))
                    emit("ok".encodeToByteString())
                }))
            }
            val scope = CoroutineScope(loop)
            try {
                val result = scope.async(start = CoroutineStart.UNDISPATCHED) {
                    val response = withContext(trace) { client(request) }
                    assertNull(Context.current().get(key))
                    response.body.decodeToString()
                }
                assertEquals(if (pause) 1 else 0, loop.size)
                assertNull(Context.current().get(key))
                if (pause) loop.step()
                assertTrue(result.isCompleted)
                assertEquals("ok", runBlocking { result.await() })
                assertEquals(0, loop.size)
                assertNull(Context.current().get(key))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun `a suspending byte reader shares the exchange job and unwinds its trace`() = runBlocking {
        val key = ContextKey.named<String>("reader")
        val trace = Context.root().with(key, "call").asContextElement()
        var exchange: Job? = null
        val client = HttpClient {
            exchange = currentCoroutineContext().job
            yield()
            Response(Status.Ok, body = Content("ok"))
        }
        withContext(trace) {
            val caller = currentCoroutineContext().job
            val body = client.exchange(request) {
                assertNotSame(caller, currentCoroutineContext().job)
                assertSame(exchange, currentCoroutineContext().job)
                assertEquals("call", Context.current().get(key))
                yield()
                assertSame(exchange, currentCoroutineContext().job)
                assertEquals("call", Context.current().get(key))
                it.body.decodeToString()
            }
            assertEquals("ok", body)
            assertTrue(checkNotNull(exchange).isCompleted)
            assertSame(caller, currentCoroutineContext().job)
        }
        assertNull(Context.current().get(key))
    }

    @Test
    fun `a completed retry response does not hide an unread earlier stream`() = runBlocking {
        val ended = mutableListOf<Int>()
        var attempt = 0
        val retry: Middleware = { next -> { req -> next(req); next(req) } }
        val client = HttpClient {
            val id = ++attempt
            Response(Status.Ok, body = Content(flow {
                try {
                    emit("response $id".encodeToByteString())
                } finally {
                    ended += id
                }
            }))
        }.with(retry)
        assertEquals("response 2", client(request).body.decodeToString())
        assertEquals([2, 1], ended)
    }

    @Test
    fun `a completed stream still expires and the call waits for the upload`() = runBlocking {
        val upload = CompletableDeferred<Unit>()
        val client = HttpClient {
            callWaitsFor(upload)
            Response(Status.Ok, body = Content(flow { emit("ok".encodeToByteString()) }))
        }
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            client.exchange(request) {
                assertEquals("ok", it.body.decodeToString())
                it.body
            }
        }
        assertFalse(result.isCompleted)
        upload.complete(Unit)
        val expired = result.await()
        assertFailsWith<StreamOver> { expired.decodeToString() }
        Unit
    }
}
