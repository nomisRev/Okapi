package http.netty

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import testing.scenario

class HeldDispatcherTest {
    @Test
    fun `a queued start runs only after release`() = runBlocking { scenario {
        val dispatcher = HeldDispatcher(held = true)
        val ran = CompletableDeferred<Unit>()
        val call = async(dispatcher) { ran.complete(Unit) }
        try {
            // async has called dispatch synchronously, so this checks a queued task rather than racing a worker.
            assertFalse(ran.isCompleted)
            dispatcher.release()
            call.await()
            assertTrue(ran.isCompleted)
        } finally { dispatcher.release() }
    } }

    @Test
    fun `cancellation of a held continuation runs cleanup on release`() = runBlocking { scenario {
        val dispatcher = HeldDispatcher(held = true)
        val resume = CompletableDeferred<Unit>()
        val cleaned = event("held continuation cleaned up")
        val call = async(dispatcher, start = CoroutineStart.UNDISPATCHED) {
            try { resume.await(); error("A cancelled continuation must not run") }
            finally { cleaned.signal() }
        }
        try {
            resume.complete(Unit) // Dispatch queues the continuation before complete returns.
            call.cancel()
        } finally { dispatcher.release() }
        call.cancelAndJoin()
        cleaned.await()
    } }
}
