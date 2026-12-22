@file:OptIn(ExperimentalApi::class)

package example.kotel

import http.Headers
import http.Middleware
import http.Operation
import io.opentelemetry.kotlin.ExperimentalApi
import io.opentelemetry.kotlin.context.Context
import io.opentelemetry.kotlin.propagation.TextMapGetter
import io.opentelemetry.kotlin.propagation.TextMapPropagator
import io.opentelemetry.kotlin.tracing.Span
import io.opentelemetry.kotlin.tracing.SpanKind
import io.opentelemetry.kotlin.tracing.Tracer
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

// The three functions of `Tracing.kt` on OpenTelemetry Kotlin (`io.opentelemetry.kotlin`), as they were on 2026-12-22.
// Parked: of the targets of `http`, OpenTelemetry Kotlin 0.12.0 has the JVM alone.
//
// The runner does not compile this file. It ran in a scratch project on the JVM, with `io.opentelemetry.kotlin:api:0.12.0`
// and `compat:0.12.0` over the Java SDK (`OpenTelemetrySdk.….build().toOtelKotlinApi()`): one trace with the request, the
// span of the application and its two calls, and `traceparent` was sent. A span that fails is not marked as an error here.
//
// Nothing here is of the JVM: the imports are the API of OpenTelemetry Kotlin, kotlinx.coroutines and `http`.

/** Where a coroutine is in a trace. A plain element: it does not touch a thread, so it exists on every target. */
private class Within(val context: Context) : AbstractCoroutineContextElement(Within) {
    companion object Key : CoroutineContext.Key<Within>
}

private suspend fun <A> Tracer.within(name: String, kind: SpanKind, parent: Context? = null, block: suspend (Span, Context) -> A): A {
    val outer = parent ?: currentCoroutineContext()[Within]?.context ?: Context.root()
    // The parent is said, and not read from what is current on the thread: `context-coroutines` of OpenTelemetry Kotlin,
    // which makes the two agree, is a `ThreadContextElement`, for the JVM and Android only.
    val span = startSpan(name, parentContext = outer, spanKind = kind)
    val inner = Span.storeInContext(outer, span)
    return try {
        withContext(Within(inner)) { block(span, inner) }
    } finally {
        span.end()
    }
}

/** A span of the application's own work. The tracer is a context: a function that makes spans says so in its signature. */
context(tracer: Tracer)
suspend fun <A> span(name: String, block: suspend (Span) -> A): A = tracer.within(name, SpanKind.INTERNAL) { span, _ -> block(span) }

/** For `around`: the span of a request, named by its operation. It goes on with the trace that `traceparent` names. */
fun Tracer.server(propagator: TextMapPropagator = TextMapPropagator.w3cTraceContext): (Operation) -> Middleware = { operation ->
    val name = "${operation.method} ${operation.path}";
    { next ->
        { request ->
            val caller = propagator.extract(Context.root(), request.headers, Read)
            within(name, SpanKind.SERVER, caller) { _, _ -> next(request) }
        }
    }
}

/** For `HttpClient.with`: the span of a call, and the `traceparent` that tells the server which trace it is a part of. */
fun Tracer.client(propagator: TextMapPropagator = TextMapPropagator.w3cTraceContext): Middleware = { next ->
    { request ->
        within(request.method.name, SpanKind.CLIENT) { _, context ->
            var headers = request.headers
            propagator.inject(context, Unit) { _, name, value -> headers = headers + (name to value) }
            next(request.copy(headers = headers))
        }
    }
}

private object Read : TextMapGetter<Headers> {
    override fun keys(carrier: Headers): Collection<String> = List(carrier.size) { carrier.name(it) }
    override fun get(carrier: Headers, key: String): String? = carrier[key]
    override fun getAll(carrier: Headers, key: String): List<String> = listOfNotNull(carrier[key])
}
