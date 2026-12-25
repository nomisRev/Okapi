package observation

import arrow.fx.coroutines.ResourceScope
import http.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Clock
import kotlinx.coroutines.*

private const val OWNED = "The server owns this scope. Cancel the Job returned by launch instead."

class ServerScope internal constructor(private val jobs: CoroutineScope) : CoroutineScope by jobs {
    internal val serving = MutableStateFlow(false)
    internal val mounted = MutableStateFlow(false)

    // Both members shadow kotlinx.coroutines.cancel at call sites typed as ServerScope.
    @Deprecated(OWNED, level = DeprecationLevel.ERROR)
    fun cancel(cause: CancellationException? = null) = jobs.cancel(cause)

    @Deprecated(OWNED, level = DeprecationLevel.ERROR)
    fun cancel(message: String, cause: Throwable? = null) = jobs.cancel(message, cause)
}

/** Name the context in an application lambda without introducing a coroutine receiver. */
context(scope: ServerScope)
val server: ServerScope get() = scope

typealias Setup = suspend context(@HttpDsl ResourceScope, ServerScope, Clock, HttpClient, Tracer, Meter) () -> Routes

internal data class Plan(val instruments: Instruments, val setup: Setup, val wrap: Middleware = { it })

/** A cold description. Each run, test or recording acquires its own resources. */
class Application internal constructor(
    internal val open: suspend context(@HttpDsl ResourceScope) () -> Plan,
) {
    companion object {
        /** A fixed set of routes is already a complete application. */
        operator fun of(vararg routes: Route): Application = serve { Routes.of(*routes) }
    }

    /** Each group follows HttpHandler.with. The first middleware is outermost. */
    fun with(vararg middleware: Middleware): Application = Application {
        val plan = open()
        plan.copy(wrap = { handler -> plan.wrap(handler).with(*middleware) })
    }

    internal suspend fun start(
        resources: ResourceScope, server: ServerScope, clock: Clock, upstream: HttpClient,
        observe: (Instruments) -> Instruments,
    ): HttpHandler {
        val plan = context(resources) { open() }
        val instruments = observe(plan.instruments)
        val client = upstream.with(instruments.http)
        val api = context(resources, server, clock, client, instruments.tracer, instruments.meter) {
            plan.setup()
        }
        return plan.wrap(api.handler()).with(instruments.http)
    }
}

/** Describe a service. Binding to a listener is the host's responsibility. */
fun serve(
    tracing: Tracing = Tracing(Tracer.None),
    metrics: Metrics = Metrics(Meter.None),
    setup: Setup,
) = serve(Instruments(tracing, metrics), setup)

fun serve(instruments: Instruments, setup: Setup) = Application { Plan(instruments, setup) }

/** Acquire dependencies needed to describe the service, once per execution. */
fun application(create: suspend context(@HttpDsl ResourceScope) () -> Application) =
    Application { create().open() }
