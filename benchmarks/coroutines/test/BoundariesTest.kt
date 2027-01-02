package experiment

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import java.util.concurrent.Executors
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.test.*
import kotlinx.coroutines.*

class BoundariesTest {
    // Nothing advances until the test runs the next queued resume.
    private class Queue : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun step() = tasks.removeFirst().run()
        val size get() = tasks.size
    }

    private val key = ContextKey.named<String>("exchange")
    private val request = Context.root().with(key, "request").asContextElement()
    private fun current() = Context.current().get(key)

    @Test
    fun `raw entry sees the wrong ambient context even when resumption sees the right one`() {
        val queue = Queue()
        val gate = CompletableDeferred<Unit>()
        var entered = false
        var completed = false
        val block: suspend () -> Unit = {
            assertEquals("request", currentCoroutineContext().getOpenTelemetryContext().get(key))
            assertEquals("previous", current())
            entered = true
            gate.await()
            assertEquals("request", current())
        }
        val completion = Continuation<Unit>(queue + request) {
            it.getOrThrow()
            completed = true
        }
        Context.root().with(key, "previous").makeCurrent().use {
            assertSame(COROUTINE_SUSPENDED, block.startCoroutineUninterceptedOrReturn(completion))
        }
        assertTrue(entered)
        assertFalse(completed)
        gate.complete(Unit)
        queue.step()
        assertTrue(completed)
        assertNull(current())
    }

    @Test
    fun `undispatched entry installs the request and cancellation restores both thread locals`() {
        val queue = Queue()
        val local = ThreadLocal<String>()
        val parent = Job()
        val scope = CoroutineScope(parent + queue + request + local.asContextElement("child"))
        var entered = false
        var cleaned = false
        val child = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            entered = current() == "request" && local.get() == "child"
            try {
                awaitCancellation()
            } finally {
                cleaned = current() == "request" && local.get() == "child"
            }
        }
        assertTrue(entered)
        assertNull(current())
        assertNull(local.get())
        assertEquals(0, queue.size)
        parent.cancel()
        assertFalse(parent.isCompleted)
        queue.step()
        assertTrue(cleaned)
        assertTrue(child.isCancelled && parent.isCompleted)
        assertNull(current())
        assertNull(local.get())
    }

    @Test
    fun `a cancelled parent still permits an undispatched prefix but withContext checks entry`() {
        val scope = CoroutineScope(Job().also { it.cancel() } + Queue())
        var entered = false
        var inside = false
        var refused = false
        val child = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            entered = true
            try {
                withContext(EmptyCoroutineContext) { inside = true }
            } catch (e: CancellationException) {
                refused = true
                throw e
            }
        }
        assertTrue(entered && refused && child.isCancelled)
        assertFalse(inside)
    }

    @Test
    fun `nested withContext restores the reader and the worker across a thread switch`() {
        val executor = Executors.newSingleThreadExecutor()
        executor.asCoroutineDispatcher().use { worker ->
            runBlocking(Context.root().with(key, "reader").asContextElement()) {
                val caller = Thread.currentThread()
                withContext(request) {
                    assertEquals("request", current())
                    withContext(worker) {
                        assertNotSame(caller, Thread.currentThread())
                        assertEquals("request", current())
                    }
                    assertEquals("request", current())
                }
                assertEquals("reader", current())
            }
            assertNull(executor.submit<String?> { current() }.get())
        }
        assertNull(current())
    }

    @Test
    fun `a successful result can be lost on the dispatch back`() {
        val caller = Queue()
        val worker = Queue()
        val parent = Job()
        var produced = false
        var consumed = false
        var cancelled = false
        val job = CoroutineScope(parent + caller).launch {
            try {
                withContext(worker + request) { produced = current() == "request" }
                consumed = true
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        caller.step()
        worker.step()
        assertTrue(produced)
        assertNull(current())
        parent.cancel()
        caller.step()
        assertTrue(cancelled && job.isCompleted)
        assertFalse(consumed)
    }
}
