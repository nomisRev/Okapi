package observation

import http.*
import http.app.testApp
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.withContext

suspend fun Application.test(
    clock: Clock = Clock.System,
    upstream: HttpHandler = { Response(Status.NotFound) },
    check: Check,
) {
    observe(clock, upstream, check, record = false)
}

suspend fun Application.record(
    clock: Clock = Clock.System,
    upstream: HttpHandler = { Response(Status.NotFound) },
    check: Check,
): RecordedTrace = observe(clock, upstream, check, record = true).snapshot()

private suspend fun Application.observe(clock: Clock, upstream: HttpHandler, check: Check, record: Boolean): TestTrace {
    val trace = TestTrace(record)
    // The host joins the supervisor before testApp returns, including on failure.
    val uncaught = ConcurrentLinkedQueue<Throwable>()
    val handler = CoroutineExceptionHandler { _, failure -> uncaught.add(failure) }
    val problem = try {
        withContext(handler) {
            testApp(upstream, clock, app = {
                start(this, clock, contextOf<HttpClient>()) { original ->
                    Instruments(trace + original.http, trace.observing(original.tracer), original.meter)
                }
            }) { check() }
        }
        uncaught.poll() ?: return trace
    } catch (failure: Throwable) {
        failure
    }
    for (other in uncaught) if (other !== problem) problem.addSuppressed(other)
    trace.attachTo(problem)
    throw problem
}
