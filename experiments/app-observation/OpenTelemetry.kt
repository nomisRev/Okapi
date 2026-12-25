package observation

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
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*

private class Link(val context: SpanContext) : SpanLink

private class Initial(val builder: SpanBuilder) : Attributes {
    override fun text(name: String, value: String) { builder.setAttribute(name, value) }
    override fun long(name: String, value: Long) { builder.setAttribute(name, value) }
}

private class Running(val span: OtelSpan) : Attributes {
    override fun text(name: String, value: String) { span.setAttribute(name, value) }
    override fun long(name: String, value: Long) { span.setAttribute(name, value) }
}

private class OtelTracer(otel: OpenTelemetry, name: String) : Tracer {
    private val tracer = otel.getTracer(name)

    override suspend fun currentLink(): SpanLink {
        val span = OtelSpan.fromContext(currentCoroutineContext().getOpenTelemetryContext())
        return if (span.spanContext.isValid) Link(span.spanContext) else SpanLink.None
    }

    override suspend fun <A> span(
        name: String,
        parent: SpanParent,
        links: List<SpanLink>,
        attributes: Attributes.() -> Unit,
        block: suspend (Attributes) -> A,
    ): A {
        val builder = tracer.spanBuilder(name)
        val base = when (parent) {
            SpanParent.Current -> currentCoroutineContext().getOpenTelemetryContext().also { builder.setParent(it) }
            SpanParent.Root -> Context.root().also { builder.setNoParent() }
        }
        for (link in links) if (link is Link) builder.addLink(link.context)
        attributes(Initial(builder))
        val child = builder.startSpan()
        try {
            return withContext(base.with(child).asContextElement()) { block(Running(child)) }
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
        val handle = counters.computeIfAbsent(counter) { meter.counterBuilder(it.name).build() }
        val dimension = counter.dimension
        if (dimension == null) handle.add(1)
        else handle.add(1, OtelAttributes.of(OtelKey.stringKey(dimension), counter.label(value)!!))
    }
}

fun OpenTelemetry.instruments(name: String) =
    Instruments(telemetry(), OtelTracer(this, name), OtelMeter(this, name))
