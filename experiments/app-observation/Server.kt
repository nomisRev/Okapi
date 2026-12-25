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

typealias Setup = suspend context(ResourceScope, ServerScope, Clock, HttpClient, Tracer, Meter) () -> Routes

class Application internal constructor(internal val instruments: Instruments, private val setup: Setup) {
    internal suspend fun start(
        scope: http.app.ApplicationScope, clock: Clock, upstream: HttpClient,
        instruments: Instruments = this.instruments,
    ): HttpHandler {
        val client = upstream.with(instruments.http)
        val api = context(scope, ServerScope(scope), clock, client, instruments.tracer, instruments.meter) { setup() }
        return routes(api.values).with(instruments.http)
    }
}

fun application(
    tracing: Tracing = Tracing(Tracer.None),
    metrics: Metrics = Metrics(Meter.None),
    setup: Setup,
) = Application(Instruments(tracing, metrics), setup)

fun application(instruments: Instruments, setup: Setup) = Application(instruments, setup)

fun Application.run(engine: http.app.Engine, args: Array<String> = []) =
    http.app.serverApp(engine, args) { start(this, contextOf<Clock>(), contextOf<HttpClient>()) }

// Validation precedes acquisition. Only resource management is available to the factory.
fun runApplication(
    engine: http.app.Engine,
    args: Array<String> = [],
    app: suspend context(ResourceScope) () -> Application,
) = http.app.serverApp(engine, args) {
    val application = context(this) { app() }
    application.start(this, contextOf<Clock>(), contextOf<HttpClient>())
}

fun <S> runApplication(
    engine: http.app.Engine,
    settings: Config<S>,
    args: Array<String> = [],
    app: suspend context(ResourceScope) (S) -> Application,
) = http.app.serverApp(engine, settings, args) { values ->
    val application = context(this) { app(values) }
    application.start(this, contextOf<Clock>(), contextOf<HttpClient>())
}
