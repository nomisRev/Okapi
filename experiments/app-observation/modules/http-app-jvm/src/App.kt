package http.app

import arrow.continuations.SuspendApp
import arrow.core.raise.recover
import http.*
import http.config.port
import io.github.nomisrev.config.*
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import observation.Application
import observation.ApplicationHostApi
import observation.host

private val listening = port("PORT").default(Port(8080))

fun Application.run(engine: ServerEngine, args: Array<String> = []) =
    launchServer(engine, listening, args) { port -> port to this }

fun <S> runApplication(
    engine: ServerEngine,
    settings: Config<S>,
    args: Array<String> = [],
    app: (S) -> Application,
) = launchServer(engine, config(listening, settings, ::Pair), args) { [port, values] -> port to app(values) }

@OptIn(ApplicationHostApi::class)
private fun <S> launchServer(
    engine: ServerEngine,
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
            app.host(engine.at(port), log = ::println) { listener ->
                println("listening on ${listener.port.number}")
                awaitCancellation()
            }
        }
    }
}
