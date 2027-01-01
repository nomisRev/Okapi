package http.app

import arrow.continuations.SuspendApp
import arrow.fx.coroutines.ResourceScope
import kotlin.time.Duration

/**
 * Start a server process. [SuspendApp] handles SIGTERM and SIGINT and exits the process.
 * Use [serveUntilCancelled] instead inside a coroutine owned by a test or another host.
 *
 * The outer [timeout] starts at the signal. Allow for [drain], each listener's grace
 * and all remaining cleanup. A forced exit can interrupt finalizers.
 */
fun serverApp(
    drain: Duration = Duration.ZERO,
    timeout: Duration = Duration.INFINITE,
    setup: suspend ResourceScope.(ServerLifecycle) -> Unit,
) {
    checkDrain(drain)
    require(timeout.isPositive()) { "timeout must be positive" }
    SuspendApp(timeout = timeout) { serveUntilCancelled(drain, setup) }
}
