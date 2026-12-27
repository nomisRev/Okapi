package experiment

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import java.util.concurrent.Executors
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.test.*
import kotlinx.coroutines.*

class ContextOnlyTest {
    private enum class Path(val sharesJob: Boolean) {
        Standard(false), Marker(true), Framed(true), Scoped(false), Guarded(false);

        suspend fun <T> call(marker: CallMarker, block: suspend () -> T): T = when (this) {
            Standard -> withContext(marker) { block() }
            Marker -> contextOnly(marker, block)
            Framed -> framed(marker, block)
            Scoped -> scopedFrame(marker) { block() }
            Guarded -> guardedFrame(marker) { block() }
        }
    }

    private val key = ContextKey.named<String>("exchange")
    private val trace = Context.root().with(key, "call").asContextElement()
    private fun current() = Context.current().get(key)

    // A non-copyable element is allowed to inspect the job of the context being installed.
    private class InstalledJob : AbstractCoroutineContextElement(InstalledJob), ThreadContextElement<Job?> {
        companion object Key : CoroutineContext.Key<InstalledJob>
        val local = ThreadLocal<Job>()
        override fun updateThreadContext(context: CoroutineContext) =
            local.get().also { local.set(context.job) }
        override fun restoreThreadContext(context: CoroutineContext, oldState: Job?) = local.set(oldState)
    }

    @Test
    fun `a scoped frame can run with thread state belonging to a different job`() {
        for (path in Path.entries) {
            val installed = InstalledJob()
            runBlocking(installed) {
                path.call(CallMarker()) {
                    val job = currentCoroutineContext().job
                    assertEquals(path != Path.Scoped, installed.local.get() === job, path.name)
                    yield()
                    assertSame(job, installed.local.get())
                }
            }
            assertNull(installed.local.get())
        }
    }

    @Test
    fun `nested calls shadow the marker and keep an inherited trace through suspension and failure`() {
        for (path in Path.entries) {
            runBlocking(trace) {
                val outer = CallMarker()
                val inner = CallMarker()
                val caller = coroutineContext.job
                val value: String? = path.call(outer) {
                    assertEquals(path.sharesJob, caller === currentCoroutineContext().job)
                    assertEquals("call", current())
                    assertFailsWith<IllegalStateException> {
                        path.call(inner) {
                            yield()
                            assertSame(inner, currentCoroutineContext()[CallMarker])
                            assertEquals("call", currentCoroutineContext().getOpenTelemetryContext().get(key))
                            assertEquals("call", current())
                            error("read")
                        }
                    }
                    assertSame(outer, currentCoroutineContext()[CallMarker])
                    null
                }
                assertNull(value)
                assertNull(currentCoroutineContext()[CallMarker])
                assertEquals("call", current())
                assertEquals(42, path.call(outer) { 42 })
                assertFailsWith<IllegalArgumentException> { path.call(outer) { throw IllegalArgumentException() } }
            }
            assertNull(current())
        }
    }

    @Test
    fun `all paths check cancellation at entry and propagate cancellation through a suspended read`() {
        for (path in Path.entries) runBlocking(trace) {
            var entered = false
            var cleaned = false
            val child = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    path.call(CallMarker()) {
                        try {
                            awaitCancellation()
                        } finally {
                            cleaned = current() == "call"
                        }
                    }
                } finally {
                    assertFailsWith<CancellationException> { path.call(CallMarker()) { entered = true } }
                }
            }
            child.cancelAndJoin()
            assertTrue(cleaned && !entered)
        }
    }

    @Test
    fun `the shared job lets a call return with a live child`() {
        for (path in Path.entries) runBlocking {
            val release = CompletableDeferred<Unit>()
            var finished = false
            var returned = false
            val call = launch(start = CoroutineStart.UNDISPATCHED) {
                path.call(CallMarker()) {
                    CoroutineScope(currentCoroutineContext()).launch(start = CoroutineStart.UNDISPATCHED) {
                        release.await()
                        finished = true
                    }
                    Unit
                }
                returned = true
            }
            assertFalse(finished)
            assertEquals(path.sharesJob, returned)
            release.complete(Unit)
            call.join()
            assertTrue(finished && returned)
        }
    }

    @Test
    fun `self cancellation in a marker call cancels its caller and can still return a value`() {
        for (path in Path.entries) runBlocking {
            var returned = false
            var caught = false
            val caller = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    path.call(CallMarker()) { currentCoroutineContext().job.cancel() }
                    returned = true
                } catch (_: CancellationException) {
                    caught = true
                }
            }
            caller.join()
            assertEquals(path.sharesJob, caller.isCancelled)
            assertEquals(path.sharesJob, returned)
            assertEquals(!path.sharesJob, caught)
        }
    }

    @Test
    fun `a suspended marker wrapper can hide the enclosing trace boundary from restoration`() {
        for (path in Path.entries) {
            val after = runBlocking {
                withContext(trace) {
                    path.call(CallMarker()) {
                        yield()
                        assertEquals("call", current())
                    }
                }
                assertNull(currentCoroutineContext().getOpenTelemetryContext().get(key))
                current()
            }
            assertEquals(if (path == Path.Marker) "call" else null, after, path.name)
            assertNull(current())
        }
    }

    @Test
    fun `a scope waiting only for its last child returns on the caller thread`() {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
            for (path in [Path.Standard, Path.Scoped, Path.Guarded]) runBlocking {
                val caller = Thread.currentThread()
                val marker = CallMarker()
                val release = CompletableDeferred<Unit>()
                // This task cannot run until the caller has suspended waiting for its child.
                launch { release.complete(Unit) }
                val child = path.call(marker) {
                    CoroutineScope(currentCoroutineContext()).launch(worker) {
                        release.await()
                        assertNotSame(caller, Thread.currentThread())
                        assertSame(marker, currentCoroutineContext()[CallMarker])
                    }
                }
                assertTrue(child.isCompleted)
                assertSame(caller, Thread.currentThread(), path.name)
                assertNull(currentCoroutineContext()[CallMarker])
            }
        }
    }

    @Test
    fun `linked frames unwind nested traces and thread locals on success and failure`() {
        val executor = Executors.newSingleThreadExecutor()
        val local = ThreadLocal<String>()
        executor.asCoroutineDispatcher().use { worker ->
            for (path in [Path.Standard, Path.Framed, Path.Scoped, Path.Guarded]) {
                for (fail in [false, true]) runBlocking {
                    val result = runCatching {
                        withContext(trace + local.asContextElement("call")) {
                            path.call(CallMarker()) {
                                withContext(worker) {
                                    assertEquals("call", current())
                                    assertEquals("call", local.get())
                                }
                                yield()
                                if (fail) error("wire")
                                "ok"
                            }
                        }
                    }
                    if (fail) assertEquals("wire", result.exceptionOrNull()?.message)
                    else assertEquals("ok", result.getOrThrow())
                    assertNull(current(), path.name)
                    assertNull(local.get(), path.name)
                    assertTrue(executor.submit<Boolean> { current() == null && local.get() == null }.get())
                }
            }
        }
    }
}
