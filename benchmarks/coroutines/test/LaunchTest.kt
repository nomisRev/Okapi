package experiment

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.*
import kotlinx.coroutines.*

internal enum class Path {
    Standard, Owned, Prepared;

    fun launcher(scope: CoroutineScope): (suspend CoroutineScope.() -> Unit) -> Job = when (this) {
        Standard -> { block -> scope.launch(start = CoroutineStart.UNDISPATCHED, block = block) }
        Owned -> scope::ownedLaunch
        Prepared -> PreparedLaunch(scope)::start
    }
}

class LaunchTest {
    private val key = ContextKey.named<String>("exchange")
    private val local = ThreadLocal<String>()
    private val trace = Context.root().with(key, "request").asContextElement() + local.asContextElement("request")

    private class Server(path: Path, extra: CoroutineContext = EmptyCoroutineContext) {
        val parent = SupervisorJob()
        val loop = Loop()
        val failures = mutableListOf<Throwable>()
        val start = path.launcher(CoroutineScope(parent + loop + extra + CoroutineExceptionHandler { _, e -> failures += e }))

        fun stop() {
            parent.complete()
            assertTrue(parent.isCompleted)
            assertEquals(0, loop.size)
            assertTrue(failures.isEmpty(), failures.toString())
        }
    }

    @Test
    fun `only the raw launch sees the previous request until its first suspension`() {
        for (path in Path.entries) {
            val server = Server(path, trace)
            val seen = mutableListOf<String>()
            suspend fun record() {
                val logical = currentCoroutineContext().getOpenTelemetryContext().get(key)
                seen += "$logical/${Context.current().get(key)}/${local.get()}"
            }
            local.set("previous")
            val job = try {
                Context.root().with(key, "previous").makeCurrent().use {
                    server.start { record(); yield(); record() }.also {
                        assertEquals("previous", Context.current().get(key))
                        assertEquals("previous", local.get())
                    }
                }
            } finally {
                local.remove()
            }
            val expected = if (path == Path.Owned) "request/previous/previous" else "request/request/request"
            assertEquals([expected], seen, path.name)
            assertEquals(1, server.loop.size)
            assertTrue(job.isActive)
            server.loop.step()
            assertEquals([expected, "request/request/request"], seen)
            assertNull(Context.current().get(key))
            assertNull(local.get())
            assertTrue(job.isCompleted)
            server.stop()
        }
    }

    @Test
    fun `the raw job can signal shutdown before the suspended body has cleaned up`() {
        for (path in Path.entries) for (shutdown in [false, true]) {
            val server = Server(path, trace)
            val events = mutableListOf<String>()
            val job = server.start {
                try {
                    awaitCancellation()
                } finally {
                    events += "finally/${Context.current().get(key)}/${local.get()}"
                }
            }
            job.invokeOnCompletion { events += "done" }
            if (shutdown) server.parent.cancel() else job.cancel()
            assertEquals(path == Path.Owned, job.isCompleted, path.name)
            assertEquals(shutdown && path == Path.Owned, server.parent.isCompleted)
            assertEquals(1, server.loop.size)
            server.loop.step()
            val cleanup = "finally/request/request"
            assertEquals(if (path == Path.Owned) ["done", cleanup] else [cleanup, "done"], events)
            assertTrue(job.isCompleted && job.isCancelled)
            assertNull(Context.current().get(key))
            assertNull(local.get())
            server.stop()
        }
    }

    @Test
    fun `one launcher keeps overlapping request traces separate through suspending cleanup`() {
        for (path in [Path.Standard, Path.Prepared]) {
            val server = Server(path, trace)
            val events = mutableListOf<String>()
            fun record() { events += "${Context.current().get(key)}/${local.get()}" }
            val jobs = ["a", "b"].map { name ->
                server.start {
                    val inner = Context.current().with(key, name).asContextElement() + local.asContextElement(name)
                    try {
                        withContext(inner) {
                            try {
                                record()
                                awaitCancellation()
                            } finally {
                                withContext(NonCancellable) {
                                    yield()
                                    record()
                                }
                            }
                        }
                    } finally {
                        record()
                    }
                }
            }
            assertNotSame(jobs.first(), jobs.last())
            jobs.forEach { it.cancel() }
            server.parent.complete()
            repeat(2) { server.loop.step() }
            assertFalse(server.parent.isCompleted)
            assertTrue(jobs.none { it.isCompleted })
            repeat(2) {
                server.loop.step()
                assertNull(Context.current().get(key))
                assertNull(local.get())
            }
            assertEquals(["a/a", "b/b", "a/a", "request/request", "b/b", "request/request"], events)
            assertTrue(server.parent.isCompleted)
            server.stop()
        }
    }

    @Test
    fun `cancellation wins over a queued successful resume`() {
        for (path in Path.entries) {
            val server = Server(path)
            val gate = CompletableDeferred<Unit>()
            var consumed = false
            var cleaned = false
            val job = server.start {
                try {
                    gate.await()
                    consumed = true
                } finally {
                    cleaned = true
                }
            }
            gate.complete(Unit)
            assertEquals(1, server.loop.size)
            job.cancel()
            server.loop.step()
            assertTrue(cleaned && !consumed && job.isCancelled)
            server.stop()
        }
    }

    @Test
    fun `undispatched starts run even under a cancelled supervisor`() {
        for (path in Path.entries) {
            val server = Server(path)
            server.parent.cancel()
            var entered = false
            val job = server.start {
                entered = true
                ensureActive()
            }
            assertTrue(entered && job.isCancelled && job.isCompleted)
            server.stop()
        }
    }

    @Test
    fun `a child holds successful completion and a failed sibling reports exactly once`() {
        for (path in Path.entries) for (pause in [false, true]) {
            val server = Server(path)
            val gate = CompletableDeferred<Unit>()
            var bodyJob: Job? = null
            val waiting = server.start {
                bodyJob = currentCoroutineContext().job
                launch(start = CoroutineStart.UNDISPATCHED) { gate.await() }
            }
            assertSame(waiting, bodyJob)
            assertSame(waiting, server.parent.children.single())
            val failed = server.start {
                if (pause) yield()
                error("failed")
            }
            if (pause) server.loop.step()
            assertTrue(failed.isCancelled && server.parent.isActive && waiting.isActive)
            assertEquals("failed", server.failures.single().message)
            server.failures.clear()
            gate.complete(Unit)
            server.loop.step()
            assertTrue(waiting.isCompleted && !waiting.isCancelled)
            server.stop()
        }
    }
}
