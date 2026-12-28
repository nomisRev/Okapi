package experiment

import http.*
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

class GuardTest {
    private val request = Request(Method.GET, ["guard"])
    private val chunk = "ok".encodeToByteString()

    private fun client(source: Flow<ByteString>) =
        HttpClient { Response(Status.Ok, body = Content(source)) }

    @Test
    fun `closing an escaped collection leaves the reader active`() = runBlocking {
        val readers = this
        val released = CompletableDeferred<Unit>()
        val client = client(flow {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    yield()
                    released.complete(Unit)
                }
            }
        })
        val reader = client.exchange(request) { response ->
            readers.async(start = CoroutineStart.UNDISPATCHED) {
                val failure = runCatching { response.body.toByteString() }.exceptionOrNull()
                yield()
                assertIs<StreamOver>(failure)
                currentCoroutineContext().isActive
            }
        }
        assertTrue(released.isCompleted)
        assertTrue(reader.await())
    }

    @Test
    fun `a cancelled reader keeps its own cancellation`() = runBlocking {
        val readers = this
        val client = client(flow { awaitCancellation() })
        val cause = CompletableDeferred<Throwable?>()
        client.exchange(request) { response ->
            val reader = readers.launch(start = CoroutineStart.UNDISPATCHED) {
                cause.complete(runCatching { response.body.toByteString() }.exceptionOrNull())
            }
            reader.cancel(CancellationException("reader stopped"))
            reader.join()
        }
        assertEquals("reader stopped", assertIs<CancellationException>(cause.await()).message)
    }

    @Test
    fun `children of collection finish before the reader continues`() = runBlocking {
        var finished = false
        val client = client(flow {
            CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
                yield()
                finished = true
            }
            emit(chunk)
        })
        client.exchange(request) { response ->
            assertEquals(chunk, response.body.toByteString())
            assertTrue(finished)
        }
    }

    @Test
    fun `a source without cancellation checks cannot emit after reader cancellation`() = runBlocking {
        var seen = 0
        val client = client(flowOf(chunk, chunk))
        assertFailsWith<CancellationException> {
            client.exchange(request) { response ->
                response.body.chunks().collect {
                    seen++
                    currentCoroutineContext().cancel()
                }
            }
        }
        assertEquals(1, seen)
    }

    @Test
    fun `the guard rejects emissions from a different context`() = runBlocking {
        val client = client(object : Flow<ByteString> {
            override suspend fun collect(collector: FlowCollector<ByteString>) {
                withContext(CoroutineName("other")) { collector.emit(chunk) }
            }
        })
        assertFailsWith<IllegalStateException> { client(request) }
        Unit
    }

    @Test
    fun `a source cannot retry emission after the downstream failed`() = runBlocking {
        val client = client(object : Flow<ByteString> {
            override suspend fun collect(collector: FlowCollector<ByteString>) {
                try {
                    collector.emit(chunk)
                } catch (_: IllegalArgumentException) {
                    collector.emit(chunk)
                }
            }
        })
        var seen = 0
        assertFailsWith<IllegalStateException> {
            client.exchange(request) { response ->
                response.body.chunks().collect {
                    yield()
                    if (++seen == 1) throw IllegalArgumentException("downstream")
                }
            }
        }
        assertEquals(1, seen)
    }

    @Test
    fun `a suspending collector keeps the trace and queues only its own yield`() {
        val key = ContextKey.named<String>("guard")
        val trace = Context.root().with(key, "call").asContextElement()
        val loop = Loop()
        val scope = CoroutineScope(loop)
        try {
            val result = scope.async(start = CoroutineStart.UNDISPATCHED) {
                withContext(trace) {
                    HttpClient { Response(Status.Ok, body = Content(flow { emit(chunk) }, length = 2L)) }.exchange(request) { response ->
                        assertEquals(2L, (response.body as Content.Stream).length)
                        response.body.chunks().collect {
                            assertEquals("call", Context.current().get(key))
                            yield()
                            assertEquals("call", Context.current().get(key))
                            assertEquals(chunk, it)
                        }
                    }
                }
                assertNull(Context.current().get(key))
            }
            assertEquals(1, loop.size)
            assertNull(Context.current().get(key))
            loop.step()
            assertTrue(result.isCompleted)
            runBlocking { result.await() }
            assertEquals(0, loop.size)
            assertNull(Context.current().get(key))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `first ends an engine stream once and leaves the reader active`() = runBlocking {
        var releases = 0
        client(flow {
            try {
                emit(chunk)
                error("first must stop collection")
            } finally {
                releases++
            }
        }).exchange(request) { response ->
            assertEquals(chunk, response.body.chunks().first())
            assertTrue(currentCoroutineContext().isActive)
        }
        assertEquals(1, releases)
    }

    @Test
    fun `flowOn preserves the trace across a real dispatcher change`() = runBlocking {
        val key = ContextKey.named<String>("flowOn")
        val trace = Context.root().with(key, "call").asContextElement()
        val reader = Thread.currentThread()
        val client = client(flow {
            assertNotSame(reader, Thread.currentThread())
            yield()
            assertEquals("call", Context.current().get(key))
            emit(chunk)
        }.flowOn(Dispatchers.Default))
        withContext(trace) {
            client.exchange(request) { response ->
                response.body.chunks().collect {
                    yield()
                    assertSame(reader, Thread.currentThread())
                    assertEquals("call", Context.current().get(key))
                    assertEquals(chunk, it)
                }
            }
        }
        assertNull(Context.current().get(key))
    }
}
