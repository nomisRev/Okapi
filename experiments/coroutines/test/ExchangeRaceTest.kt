package experiment

import http.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow

class ExchangeRaceTest {
    private val request = Request(Method.GET, ["race"])

    private fun unread(released: AtomicInteger) = Response(Status.Ok, body = Content(flow {
        try {
            awaitCancellation()
        } finally {
            released.incrementAndGet()
        }
    }))

    @Test
    fun `cancellation just before both handoffs cannot strand a resource`() = runBlocking {
        val early = CompletableDeferred<Unit>()
        val late = CompletableDeferred<Unit>()
        val released = AtomicInteger()
        val client = HttpClient {
            callWaitsFor(early)
            currentCoroutineContext().job.cancel()
            callWaitsFor(late)
            unread(released)
        }
        assertFailsWith<CancellationException> { client.exchange(request) { } }
        assertTrue(early.isCancelled)
        assertTrue(late.isCancelled)
        assertEquals(1, released.get())
    }

    @Test
    fun `cancellation during discard still releases every stream and cancels uploads`() = runBlocking {
        val upload = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val order = mutableListOf<Int>()
        var attempts = 0
        val retry: Middleware = { next -> { req ->
            callWaitsFor(upload)
            repeat(3) { next(req) }
            Response(Status.Ok)
        } }
        val client = HttpClient {
            val attempt = ++attempts
            Response(Status.Ok, body = Content(flow {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) {
                        entered.complete(Unit)
                        resume.await()
                        order += attempt
                    }
                }
            }))
        }.with(retry)
        val call = launch(start = CoroutineStart.UNDISPATCHED) { client(request) }
        try {
            withTimeout(5_000) { entered.await() }
            call.cancel()
            assertFalse(call.isCompleted)
        } finally {
            resume.complete(Unit)
        }
        withTimeout(5_000) { call.join() }
        assertEquals([1, 2, 3], order)
        assertTrue(upload.isCancelled)
    }

    @Test
    fun `the first failed upload wins and later work is cancelled`() = runBlocking {
        val pending = CompletableDeferred<Unit>()
        val client = HttpClient {
            for (name in ["first", "second"]) {
                callWaitsFor(CompletableDeferred<Unit>().apply { completeExceptionally(IllegalStateException(name)) })
            }
            callWaitsFor(pending)
            Response(Status.Ok)
        }
        val error = assertFailsWith<IllegalStateException> { withTimeout(5_000) { client(request) } }
        assertEquals("first", error.message)
        assertTrue(pending.isCancelled)
    }

    @Test
    fun `a racing collector either owns the stream or leaves it for close`() = runBlocking {
        withTimeout(60_000) {
            val readers = this
            repeat(5_000) {
                val released = AtomicInteger()
                val client = HttpClient { unread(released) }
                val start = CompletableDeferred<Unit>()
                val reader = client.exchange(request) { response ->
                    val task = readers.async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                        start.await()
                        runCatching { response.body.toByteString() }.exceptionOrNull()
                    }
                    start.complete(Unit)
                    task
                }
                assertEquals(1, released.get())
                assertIs<StreamOver>(reader.await())
                assertEquals(1, released.get())
            }
        }
    }

    @Test
    fun `closing a call with no registrations still rejects a retained context`() = runBlocking {
        val released = AtomicInteger()
        val late = CompletableDeferred<Unit>()
        lateinit var saved: CoroutineContext
        lateinit var handler: HttpHandler
        val remember: Middleware = { next -> {
            saved = currentCoroutineContext().minusKey(Job)
            handler = next
            Response(Status.Ok)
        } }
        HttpClient { unread(released) }.with(remember)(request)
        val response = withContext(saved) {
            callWaitsFor(late)
            handler(request)
        }
        assertTrue(late.isCancelled)
        assertEquals(1, released.get())
        assertFailsWith<StreamOver> { response.body.toByteString() }
        assertEquals(1, released.get())
    }

    @Test
    fun `concurrent first registrations all belong to the call`() = runBlocking {
        withTimeout(20_000) {
            repeat(100) { round ->
                val uploads = List(8) { CompletableDeferred<Unit>() }
                val releases = List(8) { AtomicInteger() }
                val start = CompletableDeferred<Unit>()
                val fanOut: Middleware = { next -> {
                    coroutineScope {
                        for (i in uploads.indices) {
                            launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                                start.await()
                                callWaitsFor(uploads[i])
                            }
                            launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                                start.await()
                                next(Request(Method.GET, [i.toString()]))
                            }
                        }
                        start.complete(Unit)
                    }
                    Response(Status.Ok)
                } }
                val client = HttpClient { unread(releases[it.path.single().toInt()]) }.with(fanOut)
                val read = CompletableDeferred<Unit>()
                val call = async { runCatching { client.exchange(request) { read.complete(Unit) } }.exceptionOrNull() }
                read.await()
                assertFalse(call.isCompleted)
                assertTrue(uploads.all { it.isActive })
                // Rotate a failing upload so losing any position can be observed.
                val failed = round % uploads.size
                for ([index, upload] in uploads.withIndex()) {
                    if (index == failed) upload.completeExceptionally(IllegalStateException("upload $index"))
                    else upload.complete(Unit)
                }
                assertEquals("upload $failed", assertIs<IllegalStateException>(call.await()).message)
                assertTrue(releases.all { it.get() == 1 })
            }
        }
    }

    @Test
    fun `first upload and stream race success or cancellation from a retained context`() = runBlocking {
        withTimeout(60_000) {
            repeat(10_000) { round ->
                race(round % 2 == 0)
            }
        }
    }

    private suspend fun race(cancel: Boolean) = coroutineScope {
        val released = AtomicInteger()
        val upload = CompletableDeferred<Unit>()
        val start = CompletableDeferred<Unit>()
        lateinit var saved: CoroutineContext
        lateinit var handler: HttpHandler
        val together: Middleware = { next -> {
            handler = next
            saved = currentCoroutineContext().minusKey(Job) + Dispatchers.Default
            start.await()
            if (cancel) currentCoroutineContext().job.cancel()
            Response(Status.Ok)
        } }
        val client = HttpClient { unread(released) }.with(together)
        val call = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            runCatching { client(request) }.exceptionOrNull()
        }
        // Siblings deliberately outlive the exchange job, as code retaining its context can.
        val registration = launch(saved, start = CoroutineStart.UNDISPATCHED) {
            start.await()
            callWaitsFor(upload)
        }
        val stream = async(saved, start = CoroutineStart.UNDISPATCHED) {
            start.await()
            handler(request).body
        }
        start.complete(Unit)
        registration.join()
        if (cancel) {
            assertIs<CancellationException>(call.await())
            assertTrue(upload.isCancelled)
        } else {
            // An accepted upload must fail the call. A rejected one must already be cancelled.
            val failed = upload.completeExceptionally(IllegalStateException("upload"))
            val failure = call.await()
            if (failed) assertEquals("upload", assertIs<IllegalStateException>(failure).message)
            else {
                assertTrue(upload.isCancelled)
                assertNull(failure)
            }
        }
        val body = stream.await()
        assertEquals(1, released.get())
        assertFailsWith<StreamOver> { body.toByteString() }
        assertEquals(1, released.get())
    }
}
