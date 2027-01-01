package http.app

import arrow.fx.coroutines.ResourceScope
import http.HttpClient
import http.Route
import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope

/** Each execution owns its workers until the listeners have finished serving requests. */
class ServerScope internal constructor(jobs: CoroutineScope) : CoroutineScope by jobs

context(scope: ServerScope)
val server: ServerScope get() = scope

typealias Routes = List<Route>
typealias Setup = suspend context(ResourceScope, ServerScope, Clock, HttpClient, Tracer, Meter) () -> Routes

internal class Plan(val tracer: Tracer, val meter: Meter, val setup: Setup)

/** A reusable description. Each [use], [test] or [run] acquires its own resources. */
class Application internal constructor(
    internal val open: suspend context(ResourceScope) () -> Plan,
) {
    companion object {
        operator fun of(vararg routes: Route): Application {
            val fixed = routes.toList()
            return serve { fixed }
        }
    }
}

/** Build routes once per execution. Launch workers with server.launch inside [setup]. */
fun serve(tracer: Tracer = Tracer.None, meter: Meter = Meter.None, setup: Setup): Application =
    Application { Plan(tracer, meter, setup) }

/** Acquire dependencies before constructing a reusable service. */
fun application(create: suspend context(ResourceScope) () -> Application): Application =
    Application { create().open() }
