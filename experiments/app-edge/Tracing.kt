package example

import http.Headers
import http.Middleware
import http.Operation
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.Tracer
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.TextMapGetter
import io.opentelemetry.context.propagation.TextMapPropagator
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

// What an `http-otel` would be: the three places where HTTP meets a trace. Nothing here is global:
// a request, a call or a piece of work is traced because a `Tracer` was given at that place.

/** A span of the application's own work. The tracer is a context: a function that makes spans says so in its signature. */
context(tracer: Tracer)
suspend fun <A> span(name: String, block: suspend (Span) -> A): A = tracer.spanBuilder(name).within { block(it) }

/** For `around`: the span of a request, named by its operation, `GET /users/{id}`. It goes on with the trace that `traceparent` names. */
fun Tracer.server(propagator: TextMapPropagator = W3CTraceContextPropagator.getInstance()): (Operation) -> Middleware = { operation ->
    val name = "${operation.method} ${operation.path}";
    { next ->
        { request ->
            val caller = propagator.extract(Context.root(), request.headers, Read)
            spanBuilder(name).setSpanKind(SpanKind.SERVER).within(caller) { span ->
                next(request).also { span.setAttribute("http.response.status_code", it.status.code.toLong()) }
            }
        }
    }
}

/** For `HttpClient.with`: the span of a call, and the `traceparent` that tells the server which trace it is a part of. */
fun Tracer.client(propagator: TextMapPropagator = W3CTraceContextPropagator.getInstance()): Middleware = { next ->
    { request ->
        // A wire middleware sees `/users/7` and not `GET /users/{id}`: the name of this span is the method alone.
        spanBuilder(request.method.name).setSpanKind(SpanKind.CLIENT).within { span ->
            var headers = request.headers
            propagator.inject(currentCoroutineContext().getOpenTelemetryContext(), null) { _, name, value -> headers = headers + (name to value) }
            next(request.copy(headers = headers)).also { span.setAttribute("http.response.status_code", it.status.code.toLong()) }
        }
    }
}

// The span that is open is in the coroutine context, as OpenTelemetry has it for coroutines: the handler of a route and the call of a
// client have no parameter for it, and what the JVM traces by itself (JDBC, a logger) reads it from the thread.
private suspend fun <A> io.opentelemetry.api.trace.SpanBuilder.within(parent: Context? = null, block: suspend (Span) -> A): A {
    val outer = parent ?: currentCoroutineContext().getOpenTelemetryContext()
    val span = setParent(outer).startSpan()
    return try {
        withContext(outer.with(span).asContextElement()) { block(span) }
    } catch (e: Throwable) {
        span.setStatus(StatusCode.ERROR).recordException(e)
        throw e
    } finally {
        span.end()
    }
}

private object Read : TextMapGetter<Headers> {
    override fun keys(carrier: Headers): Iterable<String> = List(carrier.size) { carrier.name(it) }
    override fun get(carrier: Headers?, key: String): String? = carrier?.get(key)
}
