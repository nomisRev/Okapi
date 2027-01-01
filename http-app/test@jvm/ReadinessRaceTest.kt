package http.app

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

class ReadinessRaceTest {
    @Test
    fun `a concurrent mark cannot restore readiness after setup failure`() = runBlocking {
        repeat(100) {
            val barrier = CyclicBarrier(2)
            lateinit var lifecycle: ServerLifecycle
            var readyOnRelease = true
            val marker = async(Dispatchers.IO) {
                barrier.await(5, TimeUnit.SECONDS)
                lifecycle.markReady()
            }
            try {
                serveUntilCancelled {
                    lifecycle = it
                    onRelease { readyOnRelease = lifecycle.ready.value }
                    barrier.await(5, TimeUnit.SECONDS)
                    throw StartupFailure()
                }
            } catch (_: StartupFailure) {
                marker.await()
                assertFalse(readyOnRelease)
                assertFalse(lifecycle.ready.value)
            }
        }
    }

    private class StartupFailure : Exception()
}
