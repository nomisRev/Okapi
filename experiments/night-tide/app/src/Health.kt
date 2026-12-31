package observation

import http.*
import http.Method.GET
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

private val live = Endpoint(GET, "health/live", ok(text()))
private val ready = Endpoint(GET, "health/ready", ok(json<Map<String, Boolean>>()), case(Status.ServiceUnavailable, json<Map<String, Boolean>>()))

context(server: ServerScope)
fun health(vararg checks: Readiness): Routes {
    require(checks.distinctBy { it.name }.size == checks.size) { "Duplicate readiness check" }
    check(server.mounted.compareAndSet(false, true)) { "Mount health once per application" }
    val probes = checks.map { probe ->
        val check = probe.bind(server)
        probe.name to suspend { server.sample(probe.timeout, check) }
    }
    return [
        live.server { "up" },
        ready.server {
            val answers = coroutineScope {
                val pending = probes.map { [name, sample] -> name to async { sample() } }
                buildMap {
                    put("serving", server.serving.value)
                    for ([name, result] in pending) put(name, result.await())
                }
            }
            if (answers.values.all { it }) answers else raise(answers)
        },
    ]
}

// A blocking driver can ignore cancellation. Only wait for its answer up to the deadline.
private suspend fun ServerScope.sample(limit: Duration, check: suspend () -> Boolean): Boolean {
    val start = TimeSource.Monotonic.markNow()
    val pending = async { check() }
    return try {
        withTimeoutOrNull(limit) { pending.await() && start.elapsedNow() < limit } == true
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        false
    } finally {
        pending.cancel()
    }
}
