package http.app

import arrow.fx.coroutines.ResourceScope
import http.HttpClient
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ShutdownTest {
    private val events = mutableListOf<String>()
    private lateinit var workers: ServerScope

    private fun service(setup: suspend context(ResourceScope) () -> Unit = {}) = serve {
        contextOf<ResourceScope>().onRelease { events += "dependency" }
        workers = server
        server.launch(start = UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    yield()
                    events += "worker"
                }
            }
        }
        setup()
        []
    }

    private fun engine(bind: suspend context(ResourceScope) () -> Unit = {}) = Engine(client = {
        contextOf<ResourceScope>().onRelease { events += "client" }
        HttpClient { error("unexpected request") }
    }) { _, _ ->
        contextOf<ResourceScope>().onRelease {
            yield()
            assertTrue(workers.isActive)
            events += "listener"
        }
        bind()
        "bound"
    }

    @Test
    fun `successful use returns the result after shutdown`() = runTest {
        val result = service().use(engine(), drain = 1.seconds) { it }
        assertEquals("bound", result)
        assertEquals(1000L, currentTime)
        assertEquals(["listener", "worker", "dependency", "client"], events)
    }

    @Test
    fun `caller cancellation drains once and joins workers after listener grace`() = runTest {
        val entered = CompletableDeferred<Unit>()
        val run = launch {
            service().use(engine(), drain = 2.seconds) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        run.cancelAndJoin()
        assertEquals(2000L, currentTime)
        assertEquals(["listener", "worker", "dependency", "client"], events)
    }

    @Test
    fun `setup failure skips binding and drain`() = runTest {
        val failure = IllegalStateException("setup")
        assertSame(failure, assertFailsWith<IllegalStateException> {
            service { throw failure }.use(engine(), drain = 1.seconds) { fail("entered") }
        })
        assertEquals(0L, currentTime)
        assertEquals(["worker", "dependency", "client"], events)
    }

    @Test
    fun `a partial bind and broken finalizer preserve the startup failure`() = runTest {
        val failure = IllegalStateException("bind")
        val engine = engine {
            contextOf<ResourceScope>().onRelease { error("release") }
            throw failure
        }
        assertSame(failure, assertFailsWith<IllegalStateException> {
            service().use(engine, drain = 1.seconds) { fail("entered") }
        })
        assertEquals(0L, currentTime)
        assertEquals(["listener", "worker", "dependency", "client"], events)
    }

    @Test
    fun `cancellation while setup or bind acquires a resource never enters use or drains`() = runTest {
        for (duringBind in [false, true]) {
            events.clear()
            val finish = CompletableDeferred<Unit>()
            val acquire: suspend context(ResourceScope) () -> Unit = {
                contextOf<ResourceScope>().install({ finish.await() }) { _, _ -> events += "late" }
            }
            val run = launch(start = UNDISPATCHED) {
                val app = if (duringBind) service() else service(acquire)
                val engine = if (duringBind) engine(acquire) else engine()
                app.use(engine, drain = 1.seconds) { fail("entered") }
            }
            run.cancel()
            finish.complete(Unit)
            run.join()
            assertEquals(0L, currentTime)
            if (duringBind) assertEquals(["late", "listener", "worker", "dependency", "client"], events)
            else assertEquals(["worker", "late", "dependency", "client"], events)
        }
    }
}
