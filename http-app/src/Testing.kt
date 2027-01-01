package http.app

import http.HttpClient
import http.HttpHandler
import kotlin.time.Clock
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Exercise the real setup and shutdown in memory. Report uncaught worker failures after cleanup. */
suspend fun Application.test(
    clock: Clock = Clock.System,
    upstream: HttpHandler = { error("Unexpected outbound request") },
    check: suspend context(HttpClient) () -> Unit,
) {
    val failures = MutableStateFlow<List<Throwable>>([])
    val report = CoroutineExceptionHandler { _, failure -> failures.update { it + failure } }
    val engine = Engine(client = { HttpClient(upstream) }) { handler, _ -> HttpClient(handler) }
    val problem = try {
        host(engine, clock, Duration.ZERO, report) { client -> context(client) { check() } }
        failures.value.firstOrNull() ?: return
    } catch (failure: Throwable) {
        failure
    }
    for (other in failures.value) if (other !== problem) problem.addSuppressed(other)
    throw problem
}
