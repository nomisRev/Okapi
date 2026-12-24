package observation

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.opentelemetry.api.common.AttributeKey as OtelKey
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

private class Micrometer(private val registry: MeterRegistry) : Meter {
    override fun counter(name: String): Counter {
        val counter = registry.counter(name)
        return Counter { counter.increment() }
    }

    override fun <E : Enum<E>> counter(name: String, dimension: String): LabeledCounter<E> =
        LabeledCounter { registry.counter(name, dimension, it.name).increment() }
}

private enum class Result { Created, Rejected }

context(meter: Meter)
private fun recordAttempts() {
    val attempts = meter.counter<Result>("invitations.attempts", "outcome")
    attempts.increment(Result.Created)
    attempts.increment(Result.Rejected)
    attempts.increment(Result.Created)
}

class MetricsTest {
    @Test
    suspend fun `the application can send counters to Micrometer and spans to OpenTelemetry`() {
        val reader = InMemoryMetricReader.create()
        val spans = InMemorySpanExporter.create()
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(reader).build())
            .build()
        sdk.use {
            val otel = sdk.instruments("invitations")
            val registry = SimpleMeterRegistry()
            try {
                val mixed = Instruments(otel.http, otel.tracer, Micrometer(registry))
                application(mixed) {
                    span("import") { recordAttempts() }
                    []
                }.test {}
                assertEquals("import", spans.finishedSpanItems.single().name)
                assertEquals(2.0, registry.get("invitations.attempts").tag("outcome", "Created").counter().count())
                assertEquals(1.0, registry.get("invitations.attempts").tag("outcome", "Rejected").counter().count())
                assertEquals(0, reader.collectAllMetrics().count { it.name == "invitations.attempts" })
            } finally {
                registry.close()
            }
            application(otel) {
                recordAttempts()
                []
            }.test {}
            val points = reader.collectAllMetrics().single { it.name == "invitations.attempts" }.longSumData.points
            val key = OtelKey.stringKey("outcome")
            assertEquals(2L, points.single { it.attributes[key] == "Created" }.value)
            assertEquals(1L, points.single { it.attributes[key] == "Rejected" }.value)
        }
    }
}
