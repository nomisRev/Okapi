package observation

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

class Readiness(
    val name: String,
    val timeout: Duration = 2.seconds,
    val every: Duration? = null,
    val check: suspend () -> Boolean,
) {
    init {
        require(name.isNotBlank() && name != "serving")
        require(timeout.isPositive() && timeout.isFinite())
        require(every == null || (every.isPositive() && every.isFinite()))
    }

    internal fun bind(server: ServerScope): suspend () -> Boolean {
        val interval = every ?: return check
        val lastSuccess = MutableStateFlow<TimeMark?>(null)
        val worker = server.launch {
            while (isActive) {
                val started = TimeSource.Monotonic.markNow()
                val ok = try {
                    withTimeoutOrNull(timeout) { check() } == true && started.elapsedNow() < timeout
                } catch (_: Exception) {
                    // A nested timeout belongs to the check. Shutdown still cancels the sampler.
                    currentCoroutineContext().ensureActive()
                    false
                }
                lastSuccess.value = if (ok) TimeSource.Monotonic.markNow() else null
                delay(interval)
            }
        }
        // A blocked check can ignore cancellation. Its previous success must still expire.
        return {
            worker.isActive && lastSuccess.value?.let { it.elapsedNow() < interval + timeout } == true
        }
    }
}

context(server: ServerScope)
fun health(vararg checks: Readiness): Routes {
    require(checks.distinctBy { it.name }.size == checks.size) { "Duplicate readiness check" }
    return server.probes(checks)
}
