package observation

import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resourceScope
import http.*
import http.app.Engine
import kotlin.time.Clock
import kotlin.time.Duration
import kotlinx.coroutines.*

@RequiresOptIn("For application host implementations. Use run, use, test or record to execute an application.")
annotation class ApplicationHostApi

/** Use the binding for the duration of [block], then close it before workers and resources. */
@OptIn(ApplicationHostApi::class)
suspend fun <Binding, A> Application.use(
    engine: Engine<Binding>,
    clock: Clock = Clock.System,
    drain: Duration = Duration.ZERO,
    block: suspend (Binding) -> A,
): A = host(engine, clock, drain, run = block)

/** Configure instrumentation and lifecycle logging for a host such as a test runner or process launcher. */
@ApplicationHostApi
suspend fun <Binding, A> Application.host(
    engine: Engine<Binding>,
    clock: Clock = Clock.System,
    drain: Duration = Duration.ZERO,
    observe: (Instruments) -> Instruments = { it },
    log: (String) -> Unit = {},
    run: suspend (Binding) -> A,
): A = resourceScope {
    val upstream = context(this) { engine.client() }
    // The host controls when workers are cancelled, including when its caller is cancelled.
    val jobs = SupervisorJob()
    val server = ServerScope(CoroutineScope(currentCoroutineContext() + jobs + CoroutineName("application")))
    try {
        val handler = start(this, server, clock, upstream, observe)
        try {
            resourceScope {
                val binding = context(this) { engine.bind(handler, clock) }
                server.serving.value = true
                try {
                    run(binding)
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
