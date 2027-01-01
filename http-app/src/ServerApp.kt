package http.app

import arrow.continuations.SuspendApp
import arrow.fx.coroutines.resourceScope
import http.routes
import kotlin.time.Clock
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Bind for the duration of [block]. Close listeners before workers, then release dependencies. */
suspend fun <Binding, A> Application.use(
    engine: Engine<Binding>,
    clock: Clock = Clock.System,
    drain: Duration = Duration.ZERO,
    block: suspend (Binding) -> A,
): A = host(engine, clock, drain, null, block)

internal suspend fun <Binding, A> Application.host(
    engine: Engine<Binding>,
    clock: Clock,
    drain: Duration,
    workerFailures: CoroutineExceptionHandler?,
    block: suspend (Binding) -> A,
): A {
    checkDrain(drain)
    val caller = currentCoroutineContext()
    caller.ensureActive()
    return resourceScope {
        val client = context(this) { engine.client() }
        caller.ensureActive()
        val plan = context(this) { open() }
        caller.ensureActive()

        // Caller cancellation starts shutdown. Workers must survive until listener grace ends.
        val jobs = SupervisorJob()
        val report = workerFailures ?: caller[CoroutineExceptionHandler]
            ?: CoroutineExceptionHandler { _, e -> e.printStackTrace() }
        val server = ServerScope(CoroutineScope(caller + jobs + report))
        try {
            val api = context(this, server, clock, client, plan.tracer, plan.meter) { plan.setup() }
            caller.ensureActive()
            val handler = routes(api)
            resourceScope {
                val binding = context(this) { engine.bind(handler, clock) }
                caller.ensureActive()
                try {
                    block(binding)
                } finally {
                    if (drain > Duration.ZERO) withContext(NonCancellable) { delay(drain) }
                }
            }
        } finally {
            withContext(NonCancellable) { jobs.cancelAndJoin() }
        }
    }
}

/** Start a process. SuspendApp handles signals and exits. [timeout] covers drain, grace and cleanup. */
fun <Binding> Application.run(
    engine: Engine<Binding>,
    clock: Clock = Clock.System,
    drain: Duration = Duration.ZERO,
    timeout: Duration = Duration.INFINITE,
) {
    checkDrain(drain)
    require(timeout.isPositive()) { "timeout must be positive" }
    SuspendApp(timeout = timeout) { use(engine, clock, drain) { awaitCancellation() } }
}

private fun checkDrain(drain: Duration) {
    require(drain.isFinite() && !drain.isNegative()) { "drain must be finite and nonnegative" }
}
