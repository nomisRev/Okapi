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
    // The host joins the supervisor before testApp returns, including on failure.
    val uncaught = ConcurrentLinkedQueue<Throwable>()
    val handler = CoroutineExceptionHandler { _, failure -> uncaught.add(failure) }
    val problem = try {
        withContext(handler) {
            testApp(upstream, clock, app = { start(this, clock, contextOf<HttpClient>()) }) { check() }
        }
        uncaught.poll() ?: return
    } catch (failure: Throwable) {
        failure
    }
    for (other in uncaught) if (other !== problem) problem.addSuppressed(other)
    throw problem
}
