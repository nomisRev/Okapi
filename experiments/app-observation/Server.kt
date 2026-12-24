package observation

import arrow.fx.coroutines.ResourceScope
import http.*
import http.app.testApp
import http.otel.telemetry
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span as OtelSpan
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Clock
import kotlinx.coroutines.*

private class Attributes(val span: OtelSpan) : Span {
    override fun text(name: String, value: String) { span.setAttribute(name, value) }
    override fun long(name: String, value: Long) { span.setAttribute(name, value) }
}

private class OtelTracer(otel: OpenTelemetry) : Tracer {
    private val tracer = otel.getTracer("invitations")

    override suspend fun <A> span(name: String, block: suspend (Span) -> A): A {
        val parent = currentCoroutineContext().getOpenTelemetryContext()
        val child = tracer.spanBuilder(name).setParent(parent).startSpan()
        try {
            return withContext(parent.with(child).asContextElement()) { block(Attributes(child)) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            child.setStatus(StatusCode.ERROR)
            throw failure
        } finally {
            child.end()
        }
    }
}

private class OtelMeter(otel: OpenTelemetry) : Meter {
    private val meter = otel.getMeter("invitations")

    override fun counter(name: String): Counter {
        val counter = meter.counterBuilder(name).build()
        return Counter { counter.add(1) }
    }
}

class ServerScope internal constructor(private val jobs: CoroutineScope) {
    internal fun start(context: CoroutineContext, block: suspend () -> Unit): Job {
        require(context[Job] == null) { "A Job would replace the application supervisor." }
        return jobs.launch(context) { block() }
    }

    internal var telemetry: Telemetry = Telemetry.None
        private set

    internal fun install(backend: Telemetry) {
        check(telemetry === Telemetry.None) { "One HTTP observer per server" }
        telemetry = backend
    }
}

/** Start an application job. The context may include a dispatcher or CoroutineName, but no Job. */
context(server: ServerScope)
fun background(context: CoroutineContext = EmptyCoroutineContext, block: suspend () -> Unit): Job =
    server.start(context, block)

// Install the HTTP observer on this server. Pass its instrumented client and instruments to setup.
context(server: ServerScope, upstream: HttpClient)
suspend fun observed(
    otel: OpenTelemetry,
    build: suspend context(HttpClient, Tracer, Meter) () -> Routes,
): Routes {
    val http = otel.telemetry()
    server.install(http)
    return context(upstream.with(http), OtelTracer(otel), OtelMeter(otel)) { build() }
}

typealias Setup = suspend context(ResourceScope, ServerScope, Clock, HttpClient) () -> Routes

class Application internal constructor(private val setup: Setup) {
    internal suspend fun start(
        scope: http.app.ApplicationScope, clock: Clock, upstream: HttpClient,
    ): HttpHandler {
        val server = ServerScope(scope)
        val api = context(scope, server, clock, upstream) { setup() }
        return routes(api.values).with(server.telemetry)
    }
}

fun application(setup: Setup) = Application(setup)

fun Application.run(engine: http.app.Engine, args: Array<String> = []) =
    http.app.serverApp(engine, args) { start(this, contextOf<Clock>(), contextOf<HttpClient>()) }

suspend fun Application.test(
    clock: Clock = Clock.System,
    upstream: HttpHandler = { Response(Status.NotFound) },
    check: Check,
) = testApp(upstream, clock, app = { start(this, clock, contextOf<HttpClient>()) }) { check() }
