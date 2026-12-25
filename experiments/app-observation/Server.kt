package observation

import arrow.fx.coroutines.ResourceScope
import http.*
import io.github.nomisrev.config.Config
import kotlin.time.Clock
import kotlinx.coroutines.*

private const val OWNED = "The server owns this scope. Cancel the Job returned by launch instead."

class ServerScope internal constructor(private val jobs: http.app.ApplicationScope) : CoroutineScope by jobs {
    internal fun probes(checks: Array<out Readiness>): Routes {
        check(!mounted) { "Mount health once per application" }
        mounted = true
        for (probe in checks) jobs.ready(probe.name, probe.timeout, probe.bind(this))
        return Routes.of(*jobs.health.toTypedArray())
    }

    private var mounted = false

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
    /** Each group follows HttpHandler.with. The first middleware is outermost. */
    fun with(vararg middleware: Middleware): Application = Application {
        val plan = open()
        plan.copy(wrap = { handler -> plan.wrap(handler).with(*middleware) })
    }

    internal suspend fun start(
        scope: http.app.ApplicationScope, clock: Clock, upstream: HttpClient,
        observe: (Instruments) -> Instruments = { it },
    ): HttpHandler {
        val plan = context(scope) { open() }
        val instruments = observe(plan.instruments)
        val client = upstream.with(instruments.http)
        val api = context(scope, ServerScope(scope), clock, client, instruments.tracer, instruments.meter) {
            plan.setup()
        }
        return plan.wrap(routes(api.values)).with(instruments.http)
    }
}

fun application(
    tracing: Tracing = Tracing(Tracer.None),
    metrics: Metrics = Metrics(Meter.None),
    setup: Setup,
) = application(Instruments(tracing, metrics), setup)

fun application(instruments: Instruments, setup: Setup) = Application { Plan(instruments, setup) }

/** Acquire dependencies shared by the instruments and the application before setup begins. */
fun managedApplication(create: suspend context(@HttpDsl ResourceScope) () -> Application) =
    Application { create().open() }

fun Application.run(engine: http.app.Engine, args: Array<String> = []) =
    http.app.serverApp(engine, args) { start(this, contextOf<Clock>(), contextOf<HttpClient>()) }

fun <S> runApplication(
    engine: http.app.Engine,
    settings: Config<S>,
    args: Array<String> = [],
    app: (S) -> Application,
) = http.app.serverApp(engine, settings, args) { values ->
    app(values).start(this, contextOf<Clock>(), contextOf<HttpClient>())
}
