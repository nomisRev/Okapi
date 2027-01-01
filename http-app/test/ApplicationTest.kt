package http.app

import arrow.fx.coroutines.ResourceScope
import http.*
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ApplicationTest {
    private val quote = Endpoint.get("quote").returns(ok(text()))
    private val data = Endpoint.get("data").returns(ok(text()))

    @Test
    fun `a fixed application uses the in-memory client`() = runTest {
        val app: Application = [quote.server { "fixed" }]
        app.test { assertEquals("fixed", quote()) }
    }

    @Test
    fun `each run supplies its own clock and upstream alongside configured instruments`() = runTest {
        val events = mutableListOf<String>()
        val clock = object : Clock by Clock.System {}
        val tracer = object : Tracer {
            override suspend fun <A> span(name: String, block: suspend () -> A): A {
                events += name
                return block()
            }
        }
        val app = application {
            events += "open"
            contextOf<ResourceScope>().onRelease { events += "close" }
            serve(tracer, Meter { events += it }) {
                assertSame(clock, contextOf<Clock>())
                val value = contextOf<Tracer>().span("load") { data() }
                contextOf<Meter>().increment("loaded")
                [quote.server { value }]
            }
        }
        assertTrue(events.isEmpty())
        for (value in ["a", "b"]) {
            app.test(clock, upstream = routes(data.server { value })) {
                assertEquals(value, quote())
            }
        }
        assertEquals(["open", "load", "loaded", "close", "open", "load", "loaded", "close"], events)
    }

    @Test
    fun `overlapping executions have independent supervisors`() = runTest {
        val scopes = mutableListOf<ServerScope>()
        val app = serve {
            scopes += server
            []
        }
        val a = launch(start = UNDISPATCHED) { app.test { awaitCancellation() } }
        app.test {
            assertEquals(2, scopes.size)
            assertNotSame(scopes.first(), scopes.last())
            a.cancelAndJoin()
            assertFalse(scopes.first().isActive)
            assertTrue(scopes.last().isActive)
        }
        assertFalse(scopes.last().isActive)
    }

    @Test
    fun `worker failure spares siblings and is reported after cleanup`() = runTest {
        val events = mutableListOf<String>()
        val failure = IllegalStateException("worker")
        val app = serve {
            contextOf<ResourceScope>().onRelease { events += "dependency" }
            server.launch(start = UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    events += "sibling"
                }
            }
            server.launch(start = UNDISPATCHED) { throw failure }
            []
        }
        val thrown = assertFailsWith<IllegalStateException> {
            app.test {
                assertTrue(events.isEmpty())
                events += "serving"
            }
        }
        assertSame(failure, thrown)
        assertEquals(["serving", "sibling", "dependency"], events)
    }

    @Test
    fun `a failing finalizer remains primary when a worker also fails`() = runTest {
        val cleanup = IllegalArgumentException("release")
        val worker = IllegalStateException("worker")
        val app = serve {
            contextOf<ResourceScope>().onRelease { throw cleanup }
            server.launch(start = UNDISPATCHED) { throw worker }
            []
        }
        assertSame(cleanup, assertFailsWith<IllegalArgumentException> { app.test {} })
        assertTrue(worker in cleanup.suppressedExceptions)
    }

    @Test
    fun `invalid drain fails before client acquisition`() = runTest {
        val engine = Engine(client = { error("client") }) { _, _ -> Unit }
        for (drain in [(-1).seconds, Duration.INFINITE]) {
            assertFailsWith<IllegalArgumentException> { serve { [] }.use(engine, drain = drain) {} }
        }
    }
}
