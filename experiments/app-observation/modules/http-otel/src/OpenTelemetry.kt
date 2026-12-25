package observation

import http.Request
import http.Response
import http.Status
import http.Telemetry
import http.plus
import http.otel.httpTracing
import http.otel.telemetry
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey as OtelKey
import io.opentelemetry.api.common.Attributes as OtelAttributes
import io.opentelemetry.api.metrics.LongCounter
import io.opentelemetry.api.trace.Span as OtelSpan
import io.opentelemetry.api.trace.SpanBuilder
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger
import kotlinx.coroutines.*

private class Link(val context: SpanContext) : SpanLink

private class Initial(val builder: SpanBuilder) : AttributeWriter {
    override fun text(name: String, value: String) { builder.setAttribute(name, value) }
    override fun long(name: String, value: Long) { builder.setAttribute(name, value) }
}

private class Running(val span: OtelSpan) : AttributeWriter {
    override fun text(name: String, value: String) { span.setAttribute(name, value) }
    override fun long(name: String, value: Long) { span.setAttribute(name, value) }
}

private val diagnostics = Logger.getLogger("observation.attributes")

// Only guard telemetry calls. A store failure or cancellation must still reach the caller.
internal inline fun project(block: () -> Unit) {
    try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (problem: Exception) {
        // An exception message can contain the very data the projection was supposed to omit.
        diagnostics.warning("Telemetry failed (${problem.javaClass.name})")
    }
}

// The endpoint Raise is synchronous. Its observer reads the context installed by asContextElement.
// Only the innermost application span without an explicit error policy may receive these fields.
private val automatic = ContextKey.named<OtelSpan>("application.defaultErrors")

private object DefaultErrors : Telemetry, Telemetry.Exchange {
    override suspend fun server(request: Request) = this
    override fun end(response: Response?, failure: Throwable?) {}
    override fun rejected(status: Status, reason: String?) = project {
        val current = Context.current()
        val span = current.get(automatic) ?: return@project
        if (!span.isRecording) return@project
        // The Java agent can expose another wrapper for the same span.
        val active = OtelSpan.fromContext(current).spanContext
        if (span.spanContext.traceId != active.traceId || span.spanContext.spanId != active.spanId) return@project
        val code = status.code.toString()
        span.setAttribute("api.error.status", code)
        if (reason != null) span.setAttribute("api.error.reason", reason)
        if (status.kind == Status.Kind.ServerError) {
            span.setStatus(StatusCode.ERROR)
            span.setAttribute("error.type", code)
        }
    }
}

private class OtelTracer(otel: OpenTelemetry, name: String) : Tracer {
    private val tracer = otel.getTracer(name)

    override suspend fun currentLink(): SpanLink {
        val span = OtelSpan.fromContext(currentCoroutineContext().getOpenTelemetryContext())
        return if (span.spanContext.isValid) Link(span.spanContext) else SpanLink.None
    }

    override suspend fun <I, E, O, R : O> trace(
        span: Span<I, O>,
        input: I,
        parent: SpanParent,
        links: List<SpanLink>,
        error: ErrorFields<E>?,
        block: suspend ((E) -> Unit) -> R,
    ): R {
        val builder = tracer.spanBuilder(span.name)
        val base = when (parent) {
            SpanParent.Current -> currentCoroutineContext().getOpenTelemetryContext().also { builder.setParent(it) }
            SpanParent.Root -> Context.root().also { builder.setNoParent() }
        }
        for (link in links) if (link is Link) builder.addLink(link.context)
        if (span.attributes.keys.isNotEmpty()) project { span.attributes.writeTo(Initial(builder), input) }
        val child = builder.startSpan()
        try {
            val active = if (error == null) base.with(child).with(automatic, child) else base.with(child)
            return withContext(active.asContextElement()) {
                val result = block { failure ->
                    if (child.isRecording && error != null) {
                        val writer = Running(child)
                        val fields = when (error) {
                            is Attributes -> error
                            is ErrorClassifier<E, *> -> error.attributes
                        }
                        project { fields.writeTo(writer, failure) }
                        if (error is ErrorClassifier<E, *>) project {
                            val category = error(failure)
                            error.dimension.writeTo(writer, category.label)
                            if (category.isFailure) {
                                child.setStatus(StatusCode.ERROR)
                                ErrorClassifier.errorType.writeTo(writer, category.label)
                            }
                        }
                    }
                }
                if (child.isRecording && span.result.keys.isNotEmpty()) project {
                    span.result.writeTo(Running(child), result)
                }
                result
            }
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

private class OtelMeter(otel: OpenTelemetry, name: String) : Meter {
    private val meter = otel.getMeter(name)

    private val counters = ConcurrentHashMap<Counter<*>, LongCounter>()

    override fun <A> increment(counter: Counter<A>, value: A) {
        project {
            val handle = counters.computeIfAbsent(counter) { meter.counterBuilder(it.name).build() }
            val dimension = counter.dimension
            if (dimension == null) return@project handle.add(1)
            val category = counter.category(value)!!
            val key = OtelKey.stringKey(dimension)
            val labels = if (category.isFailure) {
                OtelAttributes.of(key, category.label, OtelKey.stringKey("error.type"), category.label)
            } else OtelAttributes.of(key, category.label)
            handle.add(1, labels)
        }
    }
}

fun OpenTelemetry.tracing(name: String) =
    Tracing(OtelTracer(this, name), httpTracing() + DefaultErrors)

fun OpenTelemetry.instruments(name: String) =
    Instruments(Tracing(OtelTracer(this, name), telemetry() + DefaultErrors), Metrics(OtelMeter(this, name)))
