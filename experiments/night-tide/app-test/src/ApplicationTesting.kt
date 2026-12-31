package observation

import http.*
import http.app.Engine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.withContext

suspend fun Application.test(
    clock: Clock = Clock.System,
    upstream: HttpHandler = { Response(Status.NotFound) },
    check: suspend context(HttpClient) () -> Unit,
) {
    observe(clock, upstream, check, record = false)
}

suspend fun Application.record(
    clock: Clock = Clock.System,
    upstream: HttpHandler = { Response(Status.NotFound) },
    check: suspend context(HttpClient) () -> Unit,
): RecordedTrace = observe(clock, upstream, check, record = true).snapshot()

@OptIn(ApplicationHostApi::class)
private suspend fun Application.observe(clock: Clock, upstream: HttpHandler, check: suspend context(HttpClient) () -> Unit, record: Boolean): TestTrace {
    val trace = TestTrace(record)
    val uncaught = MutableStateFlow<List<Throwable>>([])
    val handler = CoroutineExceptionHandler { _, failure -> uncaught.update { it + failure } }
    val problem = try {
        withContext(handler) {
            host(
                engine = Engine(client = { HttpClient(upstream) }) { handler, _ -> HttpClient(handler) },
                clock = clock,
                observe = { original ->
                    val tracing = Tracing(trace.observing(original.tracer), trace + original.http)
                    Instruments(tracing, Metrics(original.meter))
                },
            ) { client -> context(client) { check() } }
        }
        // The supervisor and all its children have completed before host returns.
        uncaught.value.firstOrNull() ?: return trace
    } catch (failure: Throwable) {
        failure
    }
    for (other in uncaught.value) if (other !== problem) problem.addSuppressed(other)
    trace.attachTo(problem)
    throw problem
}
