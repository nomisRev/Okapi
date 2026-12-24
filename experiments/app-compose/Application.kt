package http.app

import arrow.fx.coroutines.ResourceScope
import http.*
import io.github.nomisrev.config.Config
import io.github.nomisrev.config.Source
import io.github.nomisrev.config.config
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// After configuration a component is an ordinary function. Calling it twice starts two instances.
typealias Factory<D, A> = suspend context(HttpClient, Clock, Telemetry) ApplicationScope.(D) -> A

// A name in diagnostics matters. A typealias expands to all three contexts at every mismatch.
class Component<D, A>(val settings: Config<Factory<D, A>>) {
    infix fun <B> then(next: Component<A, B>): Component<D, B> =
        Component(config(settings, next.settings) { first, second -> { input -> second(first(input)) } })
}

fun <S, D, A> component(
    settings: Config<S>,
    start: suspend context(HttpClient, Clock, Telemetry) ApplicationScope.(S, D) -> A,
): Component<D, A> = Component(settings.map { s -> { dependency -> start(s, dependency) } })

fun <S, T, D, A> component(
    first: Config<S>, second: Config<T>,
    start: suspend context(HttpClient, Clock, Telemetry) ApplicationScope.(S, T, D) -> A,
): Component<D, A> = Component(config(first, second) { s, t -> { dependency -> start(s, t, dependency) } })

// Both features see the same dependency. Build one router after combining them.
typealias Feature<D> = Component<D, List<Route>>

fun <S, D> feature(
    settings: Config<S>,
    start: suspend context(HttpClient, Clock, Telemetry) ApplicationScope.(S, D) -> List<Route>,
): Feature<D> = component(settings, start)

fun <S, T, D> feature(
    first: Config<S>, second: Config<T>,
    start: suspend context(HttpClient, Clock, Telemetry) ApplicationScope.(S, T, D) -> List<Route>,
): Feature<D> = component(first, second, start)

operator fun <D> Feature<D>.plus(other: Feature<D>): Feature<D> =
    Component(config(settings, other.settings) { left, right -> { dependency -> left(dependency) + right(dependency) } })

typealias Start = suspend context(Engine, HttpClient, Clock, Telemetry) ApplicationScope.() -> HttpHandler

class App(val settings: Config<Pair<Port, Start>>) {
    fun run(
        engine: Engine,
        args: Array<String> = [],
        clock: Clock = Clock.System,
        drain: Duration = Duration.ZERO,
        budget: Duration = 30.seconds,
    ) = launched(engine, settings, args, clock, drain, budget, { it.first }) { [_, start] -> start() }

    suspend fun <A> test(
        source: Source = Source("test") { null },
        upstream: HttpHandler = { Response(Status.NotFound) },
        clock: Clock = Clock.System,
        check: suspend context(HttpClient) Listeners.() -> A,
    ): A {
        val [port, start] = settings.loadOrThrow(source)
        val listeners = Listeners(HttpClient(upstream))
        return testApp(upstream, clock, app = {
            val api = context(listeners.engine) { start() }
            listeners.bind(port, api)
            api
        }) { listeners.check() }
    }
}

fun application(start: Start): App = App(listening.map { it to start })

fun <S> application(
    settings: Config<S>,
    start: suspend context(Engine, HttpClient, Clock, Telemetry) ApplicationScope.(S) -> HttpHandler,
): App = App(config(listening, settings) { port, s ->
    val run: Start = { start(s) }
    port to run
})

fun <S, D, A> application(
    settings: Config<S>, component: Component<D, A>,
    start: suspend context(Engine, HttpClient, Clock, Telemetry) ApplicationScope.(S, Factory<D, A>) -> HttpHandler,
): App = application(config(settings, component.settings, ::Pair)) { [s, build] -> start(s, build) }

// Separate inputs when sharing one dependency would give a feature more than it needs.
fun <D, A, E, B> application(
    first: Component<D, A>, second: Component<E, B>,
    start: suspend context(Engine, HttpClient, Clock, Telemetry) ApplicationScope.(Factory<D, A>, Factory<E, B>) -> HttpHandler,
): App = application(first.settings, second, start)

class Listeners internal constructor(upstream: HttpClient) {
    private val ports = mutableMapOf<Port, HttpClient>()

    fun at(port: Port): HttpClient = ports.getValue(port)

    internal fun bind(port: Port, handler: HttpHandler): Server {
        require(port !in ports) { "Already listening on $port" }
        ports[port] = HttpClient(handler)
        return Server(port)
    }

    internal val engine = object : Engine {
        context(_: ResourceScope)
        override suspend fun server(handler: HttpHandler, port: Port, clock: Clock) = bind(port, handler)

        context(_: ResourceScope)
        override suspend fun client(): HttpClient = upstream
    }
}

fun ApplicationScope.every(interval: Duration, block: suspend () -> Unit) {
    require(interval.isPositive())
    launch {
        while (true) {
            delay(interval)
            block()
        }
    }
}
