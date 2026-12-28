package experiment

import http.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex

class ExchangeRaceTest {
    private val request = Request(Method.GET, ["race"])

    private fun unread(released: AtomicInteger) = Response(Status.Ok, body = Content(flow {
        try {
            awaitCancellation()
        } finally {
            released.incrementAndGet()
        }
    }))

    // Test only. Hold the actual mutex to put cancellation exactly between opening and registration.
    // The eager baseline stores it directly. The prototype publishes a tracker on the first upload.
    private suspend fun mutex(): Mutex {
        val exchange = currentCoroutineContext().fold<Any?>(null) { found, element ->
            if (element.javaClass.name == "http.Exchange") element else found
        } ?: error("No client exchange")
        val field = exchange.javaClass.declaredFields.singleOrNull { it.name == "state" }
        val owner = if (field == null) exchange else {
            field.isAccessible = true
            checkNotNull((field.get(exchange) as AtomicReference<*>).get())
        }
        return owner.javaClass.getDeclaredField("mutex").apply { isAccessible = true }.get(owner) as Mutex
    }

    @Test
    fun `cancellation while waiting to register cannot orphan either resource`() = runBlocking {
        val first = CompletableDeferred<Unit>()
        val queued = CompletableDeferred<Unit>()
        val released = AtomicInteger()
        lateinit var lock: Mutex
        val pause: Middleware = { next -> { req ->
            callWaitsFor(first)
            lock = mutex()
            check(lock.tryLock())
            coroutineScope {
                launch(start = CoroutineStart.UNDISPATCHED) { callWaitsFor(queued) }
                launch(start = CoroutineStart.UNDISPATCHED) { next(req) }
            }
            Response(Status.Ok)
        } }
        val client = HttpClient { unread(released) }.with(pause)
        val call = launch(start = CoroutineStart.UNDISPATCHED) { client(request) }
        call.cancel()
        lock.unlock()
        withTimeout(5_000) { call.join() }
        assertEquals(Triple(true, true, 1), Triple(first.isCancelled, queued.isCancelled, released.get()))
    }

    @Test
    fun `a cancelled close waits for the mutex and drains earlier registrations`() = runBlocking {
        val upload = CompletableDeferred<Unit>()
        val released = AtomicInteger()
        lateinit var lock: Mutex
        val pause: Middleware = { next -> { req ->
            callWaitsFor(upload)
            next(req)
            lock = mutex()
            check(lock.tryLock())
            Response(Status.Ok)
        } }
        val client = HttpClient { unread(released) }.with(pause)
        val call = launch(start = CoroutineStart.UNDISPATCHED) { client(request) }
        call.cancel()
        val returned = call.isCompleted
        lock.unlock()
        withTimeout(5_000) { call.join() }
        assertFalse(returned)
        assertTrue(upload.isCancelled)
        assertEquals(1, released.get())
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
