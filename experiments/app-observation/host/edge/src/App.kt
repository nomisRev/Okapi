package http.app

import arrow.AutoCloseImplementation
import arrow.continuations.SuspendApp
import arrow.core.raise.recover
import arrow.fx.coroutines.ExitCase
import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.allocate
import arrow.fx.coroutines.resource
import arrow.fx.coroutines.resourceScope
import http.Endpoint
import http.HttpClient
import http.HttpHandler
import http.Method.GET
import http.Origin
import http.Port
import http.Route
import http.Response
import http.Server
import http.Status
import http.Telemetry
import http.with
import http.case
import http.config.port
import http.json
import http.jwt.Jwks
import http.netty.nettyClient
import http.netty.nettyServer
import http.ok
import http.server
import http.text
import io.github.nomisrev.config.Config
import io.github.nomisrev.config.Problems
import io.github.nomisrev.config.arguments
import io.github.nomisrev.config.config
import io.github.nomisrev.config.environment
import io.github.nomisrev.config.report
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtVerifier
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.system.exitProcess
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.time.TimeSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// ───────────────────────── The scope of an application ─────────────────────────

/**
 * What an application is made in. It holds the resources, as a [ResourceScope], and the jobs, as a [CoroutineScope].
 *
 * It ends in the order of who needs whom: the servers stop, then the jobs are cancelled and waited for, then the resources
 * are released, the last one first. So a request can wait for a job, and a job can use any resource, to their end.
 * A job that fails stops nothing else.
 */
@OptIn(AutoCloseImplementation::class)
interface ApplicationScope : ResourceScope, CoroutineScope {
    /** Starts a server. What [server] installs is the first to be released when the application ends. */
    suspend fun <A> serve(server: suspend context(ResourceScope) () -> A): A

    /**
     * A check that the application can serve: `ready("database") { pool.query { it.isValid(1) } }`. It has [limit] to
     * answer, also when it blocks a thread, and the checks are asked at the same time.
     */
    fun ready(name: String, limit: Duration = 2.seconds, check: suspend () -> Boolean)

    /** `GET /health/live` and `GET /health/ready`, for the application to mount where it wants them. */
    val health: List<Route>
}

/**
 * One more server of the engine of the application, on a port of its own: `serve(routes(health + metrics), config.admin)`.
 * Only where there is an engine, which is the block of [serverApp]: a part of an application that is given none starts no server.
 */
context(engine: Engine, clock: Clock)
suspend fun ApplicationScope.serve(handler: HttpHandler, port: Port): Server = serve { engine.server(handler, port, clock) }

private val live = Endpoint(GET, "health/live", ok(text()))
private val ready = Endpoint(GET, "health/ready", ok(json<Map<String, Boolean>>()), case(Status.ServiceUnavailable, json<Map<String, Boolean>>()))

/**
 * An application for as long as [block] runs, as `resourceScope { }` and `coroutineScope { }` are for theirs.
 * A program is [serverApp]. A test is [testApp], or this.
 *
 * @param drain how long the application still serves after it has said that it is not ready, for a load balancer to learn of it.
 */
@OptIn(AutoCloseImplementation::class, DelicateCoroutinesApi::class)
suspend fun <A> applicationScope(
    drain: Duration = Duration.ZERO,
    said: (String) -> Unit = {},
    block: suspend ApplicationScope.() -> A,
): A = resourceScope {
    // No parent: what ends the caller does not end the jobs. They end below, in their place.
    val jobs = CoroutineScope(currentCoroutineContext().minusKey(Job) + SupervisorJob() + CoroutineName("application"))
    val app = Application(this, jobs, said)
    var exit: ExitCase = ExitCase.Completed
    try {
        app.block()
    } catch (e: Throwable) {
        exit = ExitCase.ExitCase(e)
        throw e
    } finally {
        withContext(NonCancellable) {
            // An application that never listened has nobody to wait for: a start that fails ends at once.
            val served = app.listening
            app.draining = true
            try {
                if (served && drain > Duration.ZERO) {
                    said("not ready any more, and serving for $drain")
                    delay(drain)
                }
                // Every server is stopped, whatever the stop of another did.
                var failed: Throwable? = null
                for (stop in app.servers.asReversed()) {
                    try {
                        stop(exit)
                    } catch (e: Throwable) {
                        failed?.addSuppressed(e) ?: run { failed = e }
                    }
                }
                said("the server has stopped: no request is running")
                failed?.let { throw it }
            } finally {
                // Whatever a stop did, no job is left when the first resource is released.
                jobs.coroutineContext.job.cancelAndJoin()
                said("the jobs have ended")
            }
        }
    }
}

/** A request for `/health/ready` comes on a thread of the engine while the application is still made on another. */
@OptIn(AutoCloseImplementation::class, DelicateCoroutinesApi::class)
private class Application(resources: ResourceScope, private val jobs: CoroutineScope, private val said: (String) -> Unit) :
    ApplicationScope, ResourceScope by resources, CoroutineScope by jobs {
    val servers = CopyOnWriteArrayList<suspend (ExitCase) -> Unit>()
    private val checks = CopyOnWriteArrayList<Pair<String, suspend () -> Boolean>>()

    /** Not ready until whoever made the application says that all of it listens: [serverApp] does, after its own server. */
    @Volatile var listening = false
    @Volatile var draining = false

    override suspend fun <A> serve(server: suspend context(ResourceScope) () -> A): A {
        // Its own allocation, and not the scope's: a server stops before the jobs end, and the scope releases after them.
        val [value, stop] = resource { server() }.allocate()
        servers += stop
        return value
    }

    override fun ready(name: String, limit: Duration, check: suspend () -> Boolean) {
        checks += name to {
            // Asked in a coroutine of the application, and only waited for here: a check that blocks its thread holds no answer.
            val start = TimeSource.Monotonic.markNow()
            val asked = jobs.async { check() }
            try {
                withTimeoutOrNull(limit) { asked.await() && start.elapsedNow() < limit } ?: false.also {
                    said("not ready: $name gave no answer in $limit")
                }
            } catch (e: Exception) {
                // A timeout inside the probe only cancels the probe. Respect cancellation of the caller.
                currentCoroutineContext().ensureActive()
                said("not ready: $name: $e")
                false
            } finally {
                asked.cancel()
            }
        }
    }

    override val health: List<Route> = [
        live.server { "up" },
        ready.server {
            val answers = coroutineScope {
                val asked = checks.map { [name, check] -> name to async { check() } }
                buildMap {
                    put("serving", listening && !draining)
                    for ([name, answer] in asked) put(name, answer.await())
                }
            }
            if (answers.values.all { it }) answers else raise(answers)
        },
    ]
}

// ───────────────────────── A server as a program ─────────────────────────

/** What listens and what calls. An engine is one dependency, and it brings both. */
interface Engine {
    context(_: ResourceScope)
    suspend fun server(handler: HttpHandler, port: Port, clock: Clock): Server

    context(_: ResourceScope)
    suspend fun client(): HttpClient
}

fun netty(grace: Duration = 5.seconds): Engine = object : Engine {
    context(_: ResourceScope)
    override suspend fun server(handler: HttpHandler, port: Port, clock: Clock): Server = nettyServer(handler, port, grace = grace, clock = clock)

    context(_: ResourceScope)
    override suspend fun client(): HttpClient = nettyClient()
}

/**
 * A server as a program. The settings are read first, [settings] and the `PORT` of the server together: a program with
 * a setting that is wrong says all of them and opens nothing. Then [block] makes the application, with [engine], its
 * client and [clock] in its context, and what it returns is served until the program is told to stop.
 * Nothing is told of it: [observed] is where an application says who is.
 *
 * @param budget how long the application has to end, all of it. After it the program ends as it is.
 */
fun <S> serverApp(
    engine: Engine,
    settings: Config<S>,
    args: Array<String> = [],
    clock: Clock = Clock.System,
    drain: Duration = Duration.ZERO,
    budget: Duration = 30.seconds,
    block: suspend context(Engine, HttpClient, Clock, Telemetry) ApplicationScope.(S) -> HttpHandler,
): Unit = launched(engine, config(listening, settings, ::Pair), args, clock, drain, budget, { it.first }) { block(it.second) }

/** As [serverApp], for an application that has no settings of its own. `PORT` is still read. */
fun serverApp(
    engine: Engine,
    args: Array<String> = [],
    clock: Clock = Clock.System,
    drain: Duration = Duration.ZERO,
    budget: Duration = 30.seconds,
    block: suspend context(Engine, HttpClient, Clock, Telemetry) ApplicationScope.() -> HttpHandler,
): Unit = launched(engine, listening, args, clock, drain, budget, { it }) { block() }

private val listening = port("PORT").default(Port(8080))

private fun <A> launched(
    engine: Engine,
    all: Config<A>,
    args: Array<String>,
    clock: Clock,
    drain: Duration,
    budget: Duration,
    port: (A) -> Port,
    block: suspend context(Engine, HttpClient, Clock, Telemetry) ApplicationScope.(A) -> HttpHandler,
) {
    val config = recover({ all.load(arguments(args) overrides environment()).value }) { problems: Problems ->
        System.err.println(problems.report())
        exitProcess(78)
    }
    val failed = CoroutineExceptionHandler { context, problem -> System.err.println("${context[CoroutineName]?.name}: a job failed, and the application goes on: $problem") }
    SuspendApp(timeout = budget) {
        withContext(failed) {
            applicationScope(drain, ::println) {
                val http = engine.client()
                val handler = context(engine, http, clock, Telemetry.None) { block(config) }
                val server = serve { engine.server(handler, port(config), clock) }
                (this as Application).listening = true
                println("listening on ${server.port.number}")
                awaitCancellation()
            }
        }
    }
}

/**
 * An application in a test: no engine and no port. [app] is made as [serverApp] makes it, with [clock] and with a client
 * that reaches [upstream] and nothing else, and [test] calls what it answers, with a client for it in its context.
 */
suspend fun <A> testApp(
    upstream: HttpHandler = { Response(Status.NotFound) },
    clock: Clock = Clock.System,
    app: suspend context(HttpClient, Clock, Telemetry) ApplicationScope.() -> HttpHandler,
    test: suspend context(HttpClient) ApplicationScope.() -> A,
): A = applicationScope {
    val handler = context(HttpClient(upstream), clock, Telemetry.None) { app() }
    (this as Application).listening = true
    context(HttpClient(handler)) { test() }
}

// ───────────────────────── What a component asks of an application: contexts ─────────────────────────

context(clock: Clock)
fun now(): Instant = clock.now()

/** A client for [origin]: every request that it is given goes there. */
fun HttpClient.at(origin: String): HttpClient {
    val to = Origin(origin)
    return with({ next -> { request -> next(request.copy(origin = to)) } })
}

/** The tokens of [issuer] for [audience]. Its keys are read with the client of the application, and a token expires by its clock. */
context(http: HttpClient, clock: Clock)
inline fun <reified C> Jwt.verifier(issuer: String, audience: String, type: String? = null): JwtVerifier<C> =
    verifier(Jwks(http.at(issuer), clock = clock), issuers = [issuer], audiences = [audience], type = type, clock = clock)

// ───────────────────────── Telemetry: off until the application names one ─────────────────────────

/**
 * What [block] answers, with [telemetry] told of it: of every request that the handler is given, with the route that took
 * it, of every call that the client in the context of [block] makes, and of the work that [block] names with `span("…") { }`.
 * What is outside of it is told to nobody: a server for `/health` on a port of its own, for one.
 */
context(http: HttpClient)
suspend fun observed(telemetry: Telemetry, block: suspend context(HttpClient, Telemetry) () -> HttpHandler): HttpHandler =
    context(http.with(telemetry), telemetry) { block() }.with(telemetry)
