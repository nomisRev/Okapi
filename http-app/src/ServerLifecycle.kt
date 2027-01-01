package http.app

import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resourceScope
import kotlin.time.Duration
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One run of an application, shared by all its listeners. */
class ServerLifecycle internal constructor(private val owner: Job) {
    private val lock = Mutex()
    private val serving = MutableStateFlow(false)
    private var stopped = false

    /** True after setup and until draining begins. Dependency checks can further restrict readiness. */
    val ready: StateFlow<Boolean> = serving.asStateFlow()

    /**
     * Announce that all dependencies and listeners are available before waiting in setup.
     * Returning from setup does this automatically. Repeated and late calls have no effect.
     */
    suspend fun markReady() {
        lock.withLock {
            if (!stopped && owner.isActive) serving.value = true
        }
    }

    internal suspend fun stop(drain: Duration) {
        val wasServing = lock.withLock {
            stopped = true
            val previous = serving.value
            serving.value = false
            previous
        }
        if (wasServing) delay(drain)
    }
}

/**
 * Run a server in the caller's coroutine until cancellation. Returning from [setup] marks the
 * application ready and keeps the resources open. Call [ServerLifecycle.markReady] first if
 * setup itself waits indefinitely.
 *
 * On shutdown, an application that became ready stays open for [drain] with readiness false.
 * Resources then close in reverse acquisition order. Acquire clients before the servers using
 * them so that in-flight requests can still use them during each server's grace period.
 */
suspend fun serveUntilCancelled(
    drain: Duration = Duration.ZERO,
    setup: suspend ResourceScope.(ServerLifecycle) -> Unit,
): Nothing {
    checkDrain(drain)
    val lifecycle = ServerLifecycle(currentCoroutineContext().job)
    resourceScope {
        try {
            setup(lifecycle)
            lifecycle.markReady()
            awaitCancellation()
        } finally {
            withContext(NonCancellable) { lifecycle.stop(drain) }
        }
    }
}

internal fun checkDrain(drain: Duration) {
    require(drain.isFinite() && !drain.isNegative()) { "drain must be finite and nonnegative" }
}
