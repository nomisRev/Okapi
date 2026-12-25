package observation

import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resourceScope
import http.*
import kotlin.time.Clock
import kotlin.time.Duration
import kotlinx.coroutines.*

@RequiresOptIn("For application host implementations. Use run, test or record to execute an application.")
annotation class ApplicationHostApi

/**
 * A host binds a handler for the duration of [run]. The inner resource scope owns the
 * listener. The outer one owns application dependencies, including the instruments.
 */
@ApplicationHostApi
suspend fun <Listener, A> Application.host(
    upstream: HttpClient,
    clock: Clock = Clock.System,
    drain: Duration = Duration.ZERO,
    observe: (Instruments) -> Instruments = { it },
    log: (String) -> Unit = {},
    bind: suspend context(ResourceScope) (HttpHandler) -> Listener,
    run: suspend (Listener) -> A,
): A = resourceScope {
    // The host controls when workers are cancelled, including when its caller is cancelled.
    val jobs = SupervisorJob()
    val server = ServerScope(CoroutineScope(currentCoroutineContext() + jobs + CoroutineName("application")))
    try {
        val handler = start(this, server, clock, upstream, observe)
        try {
            resourceScope {
                val listener = context(this) { bind(handler) }
                server.serving.value = true
                try {
                    run(listener)
                } finally {
                    server.serving.value = false
                    if (drain > Duration.ZERO) withContext(NonCancellable) { delay(drain) }
                }
            }
        } finally {
            log("the server has stopped")
        }
    } finally {
        withContext(NonCancellable) { jobs.cancelAndJoin() }
        log("the jobs have ended")
    }
}
