package http.app

import arrow.continuations.SuspendApp
import arrow.core.raise.recover
import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resourceScope
import http.*
import http.config.port
import http.netty.ContextCapture
import http.netty.nettyClient
import http.netty.nettyServer
import io.github.nomisrev.config.*
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.system.exitProcess
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import observation.Application
import observation.ApplicationHostApi
import observation.host

interface Engine {
    context(_: ResourceScope)
    suspend fun server(handler: HttpHandler, port: Port, clock: Clock): Server

    context(_: ResourceScope)
    suspend fun client(): HttpClient
}

fun netty(grace: Duration = 5.seconds, capture: ContextCapture? = null): Engine = object : Engine {
    context(_: ResourceScope)
    override suspend fun server(handler: HttpHandler, port: Port, clock: Clock): Server =
        nettyServer(handler, port, context = capture ?: EmptyCoroutineContext, grace = grace, clock = clock)

    context(_: ResourceScope)
    override suspend fun client(): HttpClient = nettyClient()
}

private val listening = port("PORT").default(Port(8080))

fun Application.run(engine: Engine, args: Array<String> = []) =
    launchServer(engine, listening, args) { port -> port to this }

fun <S> runApplication(
    engine: Engine,
    settings: Config<S>,
    args: Array<String> = [],
    app: (S) -> Application,
) = launchServer(engine, config(listening, settings, ::Pair), args) { [port, values] -> port to app(values) }

@OptIn(ApplicationHostApi::class)
private fun <S> launchServer(
    engine: Engine,
    all: Config<S>,
    args: Array<String>,
    describe: (S) -> Pair<Port, Application>,
) {
    val config = recover({ all.load(arguments(args) overrides environment()).value }) { problems: Problems ->
        System.err.println(problems.report())
        exitProcess(78)
    }
    val [port, app] = describe(config)
    val failed = CoroutineExceptionHandler { context, problem ->
        System.err.println("${context[CoroutineName]?.name}: a job failed, and the application goes on: $problem")
    }
    SuspendApp(timeout = 30.seconds) {
        withContext(failed) {
            resourceScope {
                app.host(
                    upstream = engine.client(),
                    log = ::println,
                    bind = { handler -> engine.server(handler, port, Clock.System) },
                ) { listener ->
                    println("listening on ${listener.port.number}")
                    awaitCancellation()
                }
            }
        }
    }
}
