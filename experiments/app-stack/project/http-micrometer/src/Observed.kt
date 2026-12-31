package http.micrometer

import http.Operation
import http.Request
import http.Response
import http.Telemetry
import io.micrometer.core.instrument.kotlin.asContextElement
import io.micrometer.observation.Observation
import io.micrometer.observation.ObservationRegistry
import io.micrometer.observation.transport.RequestReplyReceiverContext
import io.micrometer.observation.transport.RequestReplySenderContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * The telemetry of `http` on this registry of observations: one observation `http.server.requests` for a request that a
 * server answers, one `http.client.requests` for a call of a client, and one for [Telemetry.span].
 *
 * An observation is no measurement. It is the event, and the handlers of the registry decide what becomes of it:
 * `DefaultMeterObservationHandler` makes a timer of it, the handlers of Micrometer Tracing make a span of it and read and
 * write the headers of the trace. With no handler it is nothing.
 */
fun ObservationRegistry.telemetry(): Telemetry = Observed(this)

/** What a handler reads the headers of and writes them to. [request] changes when the trace is written into a call. */
private class Carried(var request: Request)

private class Observed(private val registry: ObservationRegistry) : Telemetry {
    override suspend fun server(request: Request): Telemetry.Exchange {
        val context = RequestReplyReceiverContext<Carried, Response> { carried, name -> carried.request.headers[name] }
        val carried = Carried(request)
        context.setCarrier(carried)
        val observation = Observation.createNotStarted("http.server.requests", { context }, registry)
            .contextualName(request.method.name)
            .lowCardinalityKeyValue("method", request.method.name)
        return Open(observation.start(), carried, routed = false) { context.setResponse(it) }
    }

    override suspend fun client(operation: Operation?, request: Request): Telemetry.Exchange {
        val carried = Carried(request)
        val context = RequestReplySenderContext<Carried, Response> { to, name, value ->
            if (to != null) to.request = to.request.copy(headers = to.request.headers.without(name) + (name to value))
        }
        context.setCarrier(carried)
        request.origin?.let { context.remoteServiceAddress = "${it.scheme.text}://${it.authority}" }
        val observation = Observation.createNotStarted("http.client.requests", { context }, registry)
            .contextualName(operation?.let { "${request.method.name} ${it.path.template}" } ?: request.method.name)
            .lowCardinalityKeyValue("method", request.method.name)
            .lowCardinalityKeyValue("uri", operation?.path?.template ?: "none")
        return Open(observation.start(), carried, routed = true) { context.setResponse(it) }
    }

    override suspend fun <A> span(name: String, block: suspend () -> A): A {
        val observation = Observation.createNotStarted(name, registry).start()
        return try {
            withContext(observation.element()) { block() }
        } catch (e: Throwable) {
            if (e !is CancellationException) observation.error(e)
            throw e
        } finally {
            observation.stop()
        }
    }

    /** An observation that was started. Micrometer reads its name and its tags when it stops, so the route can be said this late. */
    private inner class Open(private val observation: Observation, private val carried: Carried, @Volatile private var routed: Boolean, private val answered: (Response) -> Unit) : Telemetry.Exchange {
        override val context: CoroutineContext = observation.element()

        // A handler wrote the headers of the trace when the observation started.
        override fun request(request: Request): Request = carried.request

        override fun routed(operation: Operation) {
            routed = true
            observation.contextualName("${carried.request.method.name} ${operation.path.template}")
            observation.lowCardinalityKeyValue("uri", operation.path.template)
        }

        override fun end(response: Response?, failure: Throwable?) {
            val status = response?.status?.code
            if (response != null) answered(response)
            if (!routed) observation.lowCardinalityKeyValue("uri", unrouted(status))
            observation.lowCardinalityKeyValue("status", status?.toString() ?: "UNKNOWN")
            observation.lowCardinalityKeyValue("outcome", outcome(status))
            observation.lowCardinalityKeyValue("exception", failure?.let { it::class.simpleName } ?: "none")
            if (failure != null) observation.error(failure)
            observation.stop()
        }
    }

    /**
     * Micrometer's own context element. It is made of what is current on the thread, so the observation is opened on
     * the thread for the moment in which the element is made. In the coroutine the element opens it again on every
     * thread that the coroutine runs on, which is how a handler of tracing makes its span the current one there.
     */
    private fun Observation.element(): CoroutineContext = openScope().use { registry.asContextElement() }
}
