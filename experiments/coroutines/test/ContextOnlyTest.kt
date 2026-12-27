package experiment

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import kotlin.test.*
import kotlinx.coroutines.*

class ContextOnlyTest {
    private enum class Path {
        Standard, Marker;

        suspend fun <T> call(marker: CallMarker, block: suspend () -> T): T = when (this) {
            Standard -> withContext(marker) { block() }
            Marker -> contextOnly(marker, block)
        }
    }

    private val key = ContextKey.named<String>("exchange")
    private val trace = Context.root().with(key, "call").asContextElement()
    private fun current() = Context.current().get(key)

    @Test
    fun `nested calls shadow the marker and keep an inherited trace through suspension and failure`() {
        for (path in Path.entries) {
            runBlocking(trace) {
                val outer = CallMarker()
                val inner = CallMarker()
                val caller = coroutineContext.job
                val value: String? = path.call(outer) {
                    assertEquals(path == Path.Marker, caller === currentCoroutineContext().job)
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
    fun `both check cancellation at entry and propagate cancellation through a suspended read`() {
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
            assertEquals(path == Path.Marker, returned)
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
            assertEquals(path == Path.Marker, caller.isCancelled)
            assertEquals(path == Path.Marker, returned)
            assertEquals(path == Path.Standard, caught)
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
}
