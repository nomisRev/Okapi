package http.micrometer

import http.Operation
import http.Request
import http.Response
import http.Telemetry
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer

/**
 * The telemetry of `http` on this registry: the timers `http.server.requests` and `http.client.requests`, with the tags that
 * Spring gives them, so a dashboard that was made for one reads the other. The values of every tag are bounded:
 * `uri` is the template of the route, `/users/{id}`, and for a request that no route took `NOT_FOUND`, `REDIRECTION` or `UNKNOWN` by its status.
 *
 * It makes no span: a registry has none. [Telemetry.span] runs its block.
 */
fun MeterRegistry.telemetry(): Telemetry = Measured(this)

private class Measured(private val registry: MeterRegistry) : Telemetry {
    override suspend fun server(request: Request): Telemetry.Exchange = Timed(registry, "http.server.requests", request.method.name, null)

    // A call that was made by hand has no template, and its path can be anything: it gets one fixed tag.
    override suspend fun client(operation: Operation?, request: Request): Telemetry.Exchange =
        Timed(registry, "http.client.requests", request.method.name, operation?.path?.template ?: "none")
}

/** One timer for one exchange. [uri] is known late for a server: when a route takes the request. */
private class Timed(private val registry: MeterRegistry, private val name: String, private val method: String, @Volatile private var uri: String?) : Telemetry.Exchange {
    private val sample = measured { Timer.start(registry) }

    override fun routed(operation: Operation) {
        uri = operation.path.template
    }

    override fun end(response: Response?, failure: Throwable?) {
        val status = response?.status?.code
        measured {
            sample?.stop(Timer.builder(name)
                // Spring's values: a status that nobody knows is "UNKNOWN", and never a number that no response had.
                .tags("method", method, "uri", uri ?: unrouted(status), "status", status?.toString() ?: "UNKNOWN", "outcome", outcome(status), "exception", failure?.let { it::class.simpleName } ?: "none")
                .register(registry))
        }
    }
}

internal fun outcome(status: Int?): String = when (status?.div(100)) {
    null -> "UNKNOWN"
    1 -> "INFORMATIONAL"
    2 -> "SUCCESS"
    3 -> "REDIRECTION"
    4 -> "CLIENT_ERROR"
    else -> "SERVER_ERROR"
}

/**
 * The `uri` of a request that no route took, as Spring's `DefaultServerRequestObservationConvention` says it: by what
 * was answered, and never by the path, which can be anything.
 */
internal fun unrouted(status: Int?): String = when {
    status == 404 -> "NOT_FOUND"
    status != null && status / 100 == 3 -> "REDIRECTION"
    else -> "UNKNOWN"
}

internal inline fun <A> measured(block: () -> A): A? = try {
    block()
} catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    java.util.logging.Logger.getLogger("http.micrometer").warning("Metric failed (${failure.javaClass.name})")
    null
}
