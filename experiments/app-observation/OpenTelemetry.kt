package observation

import http.otel.telemetry
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey as OtelKey
import io.opentelemetry.api.common.Attributes as OtelAttributes
import io.opentelemetry.api.trace.Span as OtelSpan
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import kotlinx.coroutines.*

private class Attributes(val span: OtelSpan) : Span {
    override fun text(name: String, value: String) { span.setAttribute(name, value) }
    override fun long(name: String, value: Long) { span.setAttribute(name, value) }
}

private class OtelTracer(otel: OpenTelemetry, name: String) : Tracer {
    private val tracer = otel.getTracer(name)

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

private class OtelMeter(otel: OpenTelemetry, name: String) : Meter {
    private val meter = otel.getMeter(name)

    override fun counter(name: String): Counter {
        val counter = meter.counterBuilder(name).build()
        return Counter { counter.add(1) }
    }

    override fun <E : Enum<E>> counter(name: String, dimension: String): LabeledCounter<E> {
        val counter = meter.counterBuilder(name).build()
        val key = OtelKey.stringKey(dimension)
        return LabeledCounter { counter.add(1, OtelAttributes.of(key, it.name)) }
    }
}

fun OpenTelemetry.instruments(name: String) =
    Instruments(telemetry(), OtelTracer(this, name), OtelMeter(this, name))
