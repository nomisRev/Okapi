@file:OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package experiment

import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import java.util.concurrent.Executors
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.*
import kotlinx.coroutines.*

class ThreadStateTest {
    private class Copy : AbstractCoroutineContextElement(Copy), CopyableThreadContextElement<Unit> {
        companion object Key : CoroutineContext.Key<Copy>
        var copies = 0
        override fun updateThreadContext(context: CoroutineContext) = Unit
        override fun restoreThreadContext(context: CoroutineContext, oldState: Unit) = Unit
        override fun copyForChild(): Copy = Copy().also { copies++ }
        override fun mergeForChild(overwritingElement: CoroutineContext.Element): CoroutineContext = error("no delta")
    }

    @Test
    fun `copyable elements need a new copy on each start and none on preparation`() {
        for (path in Path.entries) {
            val parent = SupervisorJob()
            val original = Copy()
            val start = path.launcher(CoroutineScope(parent + Loop() + original))
            assertEquals(0, original.copies)
            val inherited = mutableListOf<Copy>()
            repeat(2) {
                val job = start { inherited += checkNotNull(currentCoroutineContext()[Copy]) }
                assertTrue(job.isCompleted && !job.isCancelled)
            }
            assertEquals(if (path == Path.Owned) 0 else 2, original.copies)
            assertEquals(path == Path.Owned, inherited.first() === inherited.last())
            parent.complete()
        }
    }

    @Test
    fun `the prepared launcher recomputes missing dispatchers and debug contexts`() {
        val parent = SupervisorJob()
        val noDispatcher = PreparedLaunch(CoroutineScope(parent))
        assertFalse(noDispatcher.reusable)
        var selected: ContinuationInterceptor? = null
        noDispatcher.start { selected = currentCoroutineContext()[ContinuationInterceptor] }
        assertSame(Dispatchers.Default, selected)
        val prepared = PreparedLaunch(CoroutineScope(parent + Loop()))
        when (System.getProperty("kotlinx.coroutines.debug")) {
            "off" -> assertTrue(prepared.reusable)
            "on" -> assertFalse(prepared.reusable)
        }
        parent.complete()
    }

    @Test
    fun `two requests can interleave and unwind on the same worker`() {
        val key = ContextKey.named<String>("exchange")
        val local = ThreadLocal<String>()
        val executor = Executors.newSingleThreadExecutor()
        executor.asCoroutineDispatcher().use { worker ->
            for (path in Path.entries) {
                val parent = SupervisorJob()
                val caller = Thread.currentThread()
                val gates = [CompletableDeferred<Unit>(), CompletableDeferred<Unit>()]
                val states = mutableListOf<String>()
                val jobs = ["a", "b"].mapIndexed { index, name ->
                    val trace = Context.root().with(key, name).asContextElement()
                    val scope = CoroutineScope(parent + worker + trace + local.asContextElement(name))
                    val start = path.launcher(scope)
                    start {
                        check(caller === Thread.currentThread())
                        gates[index].await()
                        check(caller !== Thread.currentThread())
                        states += "$name/${Context.current().get(key)}/${local.get()}"
                        yield()
                        states += "$name/${Context.current().get(key)}/${local.get()}"
                    }
                }
                assertNull(Context.current().get(key))
                assertNull(local.get())
                // Queue both resumptions before the single worker can run either one.
                executor.submit { gates.forEach { it.complete(Unit) } }.get()
                runBlocking { withTimeout(5_000) { jobs.joinAll() } }
                assertTrue(jobs.none { it.isCancelled })
                assertEquals(["a/a/a", "b/b/b", "a/a/a", "b/b/b"], states)
                assertTrue(executor.submit<Boolean> { Context.current().get(key) == null && local.get() == null }.get())
                parent.complete()
            }
        }
    }
}
