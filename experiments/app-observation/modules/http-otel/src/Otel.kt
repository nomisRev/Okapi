package http.otel

import http.Headers
import http.Operation
import http.Request
import http.Response
import http.Telemetry
import http.target
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapGetter
import io.opentelemetry.context.propagation.TextMapSetter
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import io.opentelemetry.instrumentation.api.instrumenter.Instrumenter
import io.opentelemetry.instrumentation.api.instrumenter.SpanNameExtractor
import io.opentelemetry.instrumentation.api.semconv.http.HttpClientAttributesExtractor
import io.opentelemetry.instrumentation.api.semconv.http.HttpClientAttributesGetter
import io.opentelemetry.instrumentation.api.semconv.http.HttpClientMetrics
import io.opentelemetry.instrumentation.api.semconv.http.HttpServerAttributesExtractor
import io.opentelemetry.instrumentation.api.semconv.http.HttpServerAttributesGetter
import io.opentelemetry.instrumentation.api.semconv.http.HttpServerMetrics
import io.opentelemetry.instrumentation.api.semconv.http.HttpServerRoute
import io.opentelemetry.instrumentation.api.semconv.http.HttpServerRouteSource
import io.opentelemetry.instrumentation.api.semconv.http.HttpSpanNameExtractor
import io.opentelemetry.instrumentation.api.semconv.http.HttpSpanStatusExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

/**
 * The telemetry of `http` on this OpenTelemetry: a span and the metric `http.server.request.duration` for a request that a
 * server answers, a span, `http.client.request.duration` and a `traceparent` for a call of a client, and a span for [Telemetry.span].
 *
 * It is written as OpenTelemetry writes the instrumentation of a library, on its `Instrumenter`. So the names and the
 * attributes are those of its semantic conventions, and a span that is open already for the request, as the Java agent
 * opens one for Netty, is given the route and no second span.
 *
 * The span of a request is in the coroutine of its handler as OpenTelemetry's own context element. So what OpenTelemetry
 * traces in a Java library, a JDBC statement for one, finds it on the thread and is a child of the request.
 */
fun OpenTelemetry.telemetry(): Telemetry = Traced(this, metrics = true)

fun OpenTelemetry.httpTracing(): Telemetry = Traced(this, metrics = false)

private const val NAME = "typed-http"

/** A request as the `Instrumenter` is told it. [request] changes once, when the trace is written into the headers of a call, and [operation] once, when a route takes the request. */
private class Told(var operation: Operation?, var request: Request)

private class Traced(openTelemetry: OpenTelemetry, metrics: Boolean) : Telemetry {
    private val tracer = openTelemetry.getTracer(NAME)

    private val server: Instrumenter<Told, Response> =
        Instrumenter.builder<Told, Response>(openTelemetry, NAME, HttpSpanNameExtractor.create(Server))
            .setSpanStatusExtractor(HttpSpanStatusExtractor.create(Server))
            .addAttributesExtractor(HttpServerAttributesExtractor.create(Server))
            .addContextCustomizer(HttpServerRoute.create(Server))
            .apply { if (metrics) addOperationMetrics(HttpServerMetrics.get()) }
            .buildServerInstrumenter(Read)

    // The conventions name the span of a call by its method and, when one is known, by the template of its URL.
    private val called = SpanNameExtractor<Told> { told ->
        told.operation?.let { "${told.request.method.name} ${it.path.template}" } ?: told.request.method.name
    }

    private val client: Instrumenter<Told, Response> =
        Instrumenter.builder<Told, Response>(openTelemetry, NAME, called)
            .setSpanStatusExtractor(HttpSpanStatusExtractor.create(Client))
            .addAttributesExtractor(HttpClientAttributesExtractor.create(Client))
            .apply { if (metrics) addOperationMetrics(HttpClientMetrics.get()) }
            .buildClientInstrumenter(Write)

    override suspend fun server(request: Request): Telemetry.Exchange? {
        val outer = currentCoroutineContext().getOpenTelemetryContext()
        val told = Told(null, request)
        // A span of this request is open already, as the Java agent opens one for Netty: it is given the route, and there is no second span.
        if (!server.shouldStart(outer, told)) return Named(outer)
        return Started(server, server.start(outer, told), told)
    }

    override suspend fun client(operation: Operation?, request: Request): Telemetry.Exchange? {
        val outer = currentCoroutineContext().getOpenTelemetryContext()
        val told = Told(operation, request)
        return if (client.shouldStart(outer, told)) Started(client, client.start(outer, told), told) else null
    }

    override suspend fun <A> span(name: String, block: suspend () -> A): A {
        val outer = currentCoroutineContext().getOpenTelemetryContext()
        val span = tracer.spanBuilder(name).setParent(outer).startSpan()
        return try {
            withContext(outer.with(span).asContextElement()) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            span.setStatus(StatusCode.ERROR).recordException(e)
            throw e
        } finally {
            span.end()
        }
    }
}

/**
 * All that this backend says of an exchange: which context is its own, and how it ends. When it begins, in which
 * coroutine its stream is produced and that it ends once is written in `http`.
 */
private class Started(private val instrumenter: Instrumenter<Told, Response>, private val started: Context, private val told: Told) : Telemetry.Exchange {
    override val context = started.asContextElement()

    // `start` wrote the headers of the trace, so the request that is sent is the one that `told` holds after it.
    override fun request(request: Request): Request = told.request

    // The span was named `GET` when nobody knew the route. This names it `GET /users/{id}`.
    override fun routed(operation: Operation) {
        told.operation = operation
        HttpServerRoute.update(started, HttpServerRouteSource.CONTROLLER, operation.path.template)
    }

    override fun end(response: Response?, failure: Throwable?) = instrumenter.end(started, told, response, failure)
}

/** The span of somebody else, the Java agent for one: it is told the route, and it ends where it was started. */
private class Named(private val outer: Context) : Telemetry.Exchange {
    override fun routed(operation: Operation) {
        HttpServerRoute.update(outer, HttpServerRouteSource.CONTROLLER, operation.path.template)
    }

    override fun end(response: Response?, failure: Throwable?) {}
}

private object Server : HttpServerAttributesGetter<Told, Response> {
    override fun getHttpRequestMethod(told: Told): String = told.request.method.name
    override fun getHttpRequestHeader(told: Told, name: String): List<String> = told.request.headers.all(name)
    override fun getHttpResponseStatusCode(told: Told, response: Response, error: Throwable?): Int = response.status.code
    override fun getHttpResponseHeader(told: Told, response: Response, name: String): List<String> = response.headers.all(name)
    override fun getUrlScheme(told: Told): String? = told.request.origin?.scheme?.text
    override fun getUrlPath(told: Told): String = told.request.target().substringBefore('?')
    override fun getUrlQuery(told: Told): String? = told.request.target().substringAfter('?', "").ifEmpty { null }
    override fun getHttpRoute(told: Told): String? = told.operation?.path?.template
}

private object Client : HttpClientAttributesGetter<Told, Response> {
    override fun getHttpRequestMethod(told: Told): String = told.request.method.name
    override fun getHttpRequestHeader(told: Told, name: String): List<String> = told.request.headers.all(name)
    override fun getHttpResponseStatusCode(told: Told, response: Response, error: Throwable?): Int = response.status.code
    override fun getHttpResponseHeader(told: Told, response: Response, name: String): List<String> = response.headers.all(name)
    override fun getUrlFull(told: Told): String? = told.request.origin?.let { "${it.scheme.text}://${it.authority}${told.request.target()}" }
    override fun getServerAddress(told: Told): String? = told.request.origin?.host
    override fun getServerPort(told: Told): Int? = told.request.origin?.port?.number
}

private object Read : TextMapGetter<Told> {
    override fun keys(told: Told): Iterable<String> = told.request.headers.let { headers -> List(headers.size) { headers.name(it) } }
    override fun get(told: Told?, key: String): String? = told?.request?.headers?.get(key)
}

private object Write : TextMapSetter<Told> {
    override fun set(told: Told?, key: String, value: String) {
        if (told != null) told.request = told.request.copy(headers = told.request.headers.without(key) + (key to value))
    }
}
