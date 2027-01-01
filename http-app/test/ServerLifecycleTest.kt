package http.app

import arrow.fx.coroutines.ManagedSupervisorScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class ServerLifecycleTest {
    @Test
    fun `returning serves until cancellation and drains before release`() = runTest {
        val finish = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        lateinit var lifecycle: ServerLifecycle
        val service = launch(start = UNDISPATCHED) {
            serveUntilCancelled(2.seconds) {
                lifecycle = it
                onRelease { events += "client" }
                onRelease { events += "listener" }
                finish.await()
            }
        }
        assertFalse(lifecycle.ready.value)
        finish.complete(Unit)
        lifecycle.ready.first { it }
        assertTrue(service.isActive)
        service.cancel()
        runCurrent()
        assertFalse(lifecycle.ready.value)
        lifecycle.markReady()
        assertFalse(lifecycle.ready.value)
        assertTrue(events.isEmpty())
        service.join()
        assertEquals(2000L, currentTime)
        assertEquals(["listener", "client"], events)
    }

    @Test
    fun `concurrent runs have independent readiness and duplicate marks drain once`() = runTest {
        lateinit var first: ServerLifecycle
        lateinit var second: ServerLifecycle
        val a = launch(start = UNDISPATCHED) {
            serveUntilCancelled(1.seconds) {
                first = it
                it.markReady()
                it.markReady()
                awaitCancellation()
            }
        }
        val b = launch(start = UNDISPATCHED) {
            serveUntilCancelled(1.seconds) {
                second = it
                assertFalse(it.ready.value)
                it.markReady()
            }
        }
        assertTrue(first.ready.value)
        a.cancelAndJoin()
        assertFalse(first.ready.value)
        assertTrue(second.ready.value)
        b.cancelAndJoin()
        assertEquals(2000L, currentTime)
    }

    @Test
    fun `a bare wait never serves or drains`() = runTest {
        val service = launch(start = UNDISPATCHED) {
            serveUntilCancelled(1.seconds) {
                assertFalse(it.ready.value)
                awaitCancellation()
            }
        }
        service.cancelAndJoin()
        assertEquals(0L, currentTime)
    }

    @Test
    fun `cancellation inside acquisition releases the result without publishing readiness`() = runTest {
        val acquired = CompletableDeferred<Unit>()
        var releases = 0
        val service = launch(start = UNDISPATCHED) {
            serveUntilCancelled(1.seconds) { lifecycle ->
                install({ acquired.await() }) { _, _ -> releases++ }
                lifecycle.markReady()
                assertFalse(lifecycle.ready.value)
            }
        }
        service.cancel()
        acquired.complete(Unit)
        service.join()
        assertEquals(1, releases)
        assertEquals(0L, currentTime)
    }

    @Test
    fun `failure drains only after a mark and a broken finalizer cannot skip earlier releases`() = runTest {
        for (mark in [false, true]) {
            val events = mutableListOf<String>()
            val failure = IllegalStateException("setup")
            lateinit var lifecycle: ServerLifecycle
            val thrown = assertFailsWith<IllegalStateException> {
                serveUntilCancelled(1.seconds) {
                    lifecycle = it
                    onRelease { events += "client" }
                    onRelease {
                        events += "listener"
                        error("release")
                    }
                    if (mark) it.markReady()
                    throw failure
                }
            }
            assertSame(failure, thrown)
            lifecycle.markReady()
            assertFalse(lifecycle.ready.value)
            assertEquals(["listener", "client"], events)
            assertEquals(if (mark) 1000L else 0L, currentTime)
        }
    }

    @Test
    fun `a supervisor survives worker failure and stops between listener and client`() = runTest {
        val events = mutableListOf<String>()
        val service = launch(start = UNDISPATCHED) {
            serveUntilCancelled {
                onRelease { events += "client" }
                val jobs = ManagedSupervisorScope(CoroutineExceptionHandler { _, e -> events += e.message!! })
                jobs.launch(start = UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        events += "worker"
                    }
                }
                jobs.launch(start = UNDISPATCHED) { error("reported") }
                onRelease { events += if (jobs.isActive) "listener" else "worker already stopped" }
            }
        }
        assertTrue(service.isActive)
        assertEquals(["reported"], events)
        service.cancelAndJoin()
        assertEquals(["reported", "listener", "worker", "client"], events)
    }

    @Test
    fun `invalid drain fails before setup`() = runTest {
        for (drain in [(-1).seconds, Duration.INFINITE]) {
            assertFailsWith<IllegalArgumentException> { serveUntilCancelled(drain) { error("entered") } }
        }
    }
}
