package testing

import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest

class ScenarioTest {
    @Test fun `an event remembers its signal and broadcasts to every waiter`() = runTest {
        scenario {
            val ready = event("ready")
            val waiting = List(20) { async { ready.await(); it } }
            ready.signal()
            ready.await()
            assertEquals((0 until 20).toList(), waiting.awaitAll())
        }
    }

    @Test fun `a gate holds its worker until explicitly released`() = runTest {
        scenario {
            val gate = gate("worker")
            var passed = false
            val worker = launch { gate.pause(); passed = true }
            gate.awaitArrival()
            assertFalse(passed)
            gate.release()
            worker.join()
            assertTrue(passed)
        }
    }

    @Test fun `missing events report their names and cancel children`() = runTest {
        var cleaned = false
        val failure = assertFailsWith<AssertionError> {
            scenario(100.milliseconds) {
                val gate = gate("reservation")
                launch { try { gate.pause() } finally { cleaned = true } }
                gate.awaitArrival()
                awaitCancellation()
            }
        }
        assertTrue(cleaned)
        assertContains(failure.message!!, "reservation: arrived=signalled")
        assertContains(failure.message!!, "reservation: released=pending")
    }

    @Test fun `an exception in a worker fails the scenario and cleans its sibling`() = runTest {
        var cleaned = false
        assertFailsWith<IllegalStateException> {
            scenario {
                val ready = event("ready")
                launch { try { ready.signal(); awaitCancellation() } finally { cleaned = true } }
                ready.await()
                launch { error("worker failed") }
            }
        }
        assertTrue(cleaned)
    }

    @Test fun `duplicate signals cannot be swallowed by a callback`() = runTest {
        val failure = assertFailsWith<AssertionError> {
            scenario {
                val event = event("closed")
                event.signal()
                runCatching { event.signal() }
            }
        }
        assertContains(failure.message!!, "Event signalled twice: closed")
    }

    @Test fun `unreached events and premature releases fail`() = runTest {
        assertFailsWith<AssertionError> { scenario { event("forgotten") } }
        assertFailsWith<AssertionError> { scenario { gate("early").release() } }
        assertFailsWith<IllegalArgumentException> { scenario { event("same"); event("same") } }
    }

    @Test fun `outer cancellation stays cancellation`() = runTest {
        assertFailsWith<CancellationException> {
            withTimeout(10.milliseconds) {
                scenario { event("never").await() }
            }
        }
    }
    @Test fun `callback dispatch and cancelled waiters do not lose a signal`() = runTest {
        // Foreign dispatchers use real time; do not race them against a virtual timeout.
        withContext(Dispatchers.Default) { repeat(128) {
            scenario {
                val ready = event("callback")
                val abandoned = launch(start = CoroutineStart.UNDISPATCHED) { ready.await() }
                abandoned.cancelAndJoin()
                val waiting = List(8) { async(Dispatchers.Default) { ready.await() } }
                withContext(Dispatchers.Default) { ready.signal() }
                waiting.awaitAll()
                ready.await()
            }
        } }
    }

    @Test fun `duplicate release and duplicate arrival are failures`() = runTest {
        assertFailsWith<AssertionError> {
            scenario {
                val gate = gate("once")
                val worker = launch { gate.pause() }
                gate.awaitArrival()
                gate.release()
                worker.join()
                runCatching { gate.release() }
            }
        }
        assertFailsWith<AssertionError> {
            scenario {
                val gate = gate("once")
                val worker = launch { gate.pause() }
                gate.awaitArrival()
                gate.release()
                worker.join()
                gate.pause()
            }
        }
    }

}
