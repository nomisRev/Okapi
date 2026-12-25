package observation

import io.opentelemetry.api.common.AttributeKey as OtelKey
import io.opentelemetry.api.common.Attributes as OtelAttributes
import io.opentelemetry.api.trace.Span as OtelSpan
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.context.Context
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.LinkData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import io.opentelemetry.sdk.trace.samplers.Sampler
import io.opentelemetry.sdk.trace.samplers.SamplingResult
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.*
import org.junit.jupiter.api.Test

private data class Batch(val lifetime: Duration, val size: Int)
private val seconds = AttributeKey.long("invitation.lifetime.seconds").from(Duration::inWholeSeconds)
private val count = AttributeKey.long("batch.size")
private val send = Span<Batch>(
    "send reminders",
    seconds.from(Batch::lifetime),
    count.from { it.size.toLong() },
)

private class Sampling : Sampler {
    val atStart = mutableMapOf<String, Pair<OtelAttributes, List<LinkData>>>()

    override fun shouldSample(
        parentContext: Context, traceId: String, name: String, spanKind: SpanKind,
        attributes: OtelAttributes, parentLinks: List<LinkData>,
    ): SamplingResult {
        atStart[name] = attributes to parentLinks.toList()
        return SamplingResult.recordAndSample()
    }

    override fun getDescription() = "Record inputs at span creation"
}

class SpanTest {
    @Test
    suspend fun `a parent and links are independent and the sampler sees both links`() {
        val sampling = Sampling()
        val exported = InMemorySpanExporter.create()
        val sdk = OpenTelemetrySdk.builder().setTracerProvider(
            SdkTracerProvider.builder().setSampler(sampling)
                .addSpanProcessor(SimpleSpanProcessor.create(exported)).build(),
        ).build()
        sdk.use {
            context(sdk.instruments("invitations").tracer) {
                val a = span("invitation A") { currentSpanLink() }
                val b = span("invitation B") { currentSpanLink() }
                span("worker") {
                    val parent = OtelSpan.current().spanContext
                    span("inspect", links = [a]) {}
                    rootSpan("batch", links = [a, b]) {
                        withContext(Dispatchers.IO) {
                            yield()
                            send(Batch(1.hours, 2), links = [a, b]) { "sent" }
                        }
                    }
                    assertEquals(parent, OtelSpan.current().spanContext)
                }
                assertEquals(SpanLink.None, currentSpanLink())
            }
            val spans = exported.finishedSpanItems.associateBy { it.name }
            val a = spans.getValue("invitation A").spanId
            val b = spans.getValue("invitation B").spanId
            val worker = spans.getValue("worker")
            val inspect = spans.getValue("inspect")
            val batch = spans.getValue("batch")
            assertEquals(worker.spanId, inspect.parentSpanId)
            assertEquals(a, inspect.links.single().spanContext.spanId)
            assertFalse(batch.parentSpanContext.isValid)
            assertNotEquals(worker.traceId, batch.traceId)
            assertEquals([a, b], batch.links.map { it.spanContext.spanId })
            assertEquals(batch.spanId, spans.getValue(send.name).parentSpanId)
            val [attributes, links] = sampling.atStart.getValue(send.name)
            assertEquals([a, b], links.map { it.spanContext.spanId })
            assertEquals(3600L, attributes[OtelKey.longKey(seconds.name)])
            assertEquals(2L, attributes[OtelKey.longKey(count.name)])
            assertEquals([seconds.name, count.name], send.keys.map { it.name })
        }
    }

    @Test
    suspend fun `inline and declared inputs reach the sampler while later writes only reach the exporter`() {
        val sampling = Sampling()
        val exported = InMemorySpanExporter.create()
        OpenTelemetrySdk.builder().setTracerProvider(
            SdkTracerProvider.builder().setSampler(sampling)
                .addSpanProcessor(SimpleSpanProcessor.create(exported)).build(),
        ).build().use { sdk ->
            val create = Span("declared", seconds)
            context(sdk.instruments("invitations").tracer) {
                create(1.hours) {}
                span("inline", seconds(1.hours)) {}
                span("late") { work -> work[seconds] = 1.hours }
            }
            val key = OtelKey.longKey(seconds.name)
            assertEquals(3600L, sampling.atStart.getValue("declared").first[key])
            assertEquals(3600L, sampling.atStart.getValue("inline").first[key])
            assertNull(sampling.atStart.getValue("late").first[key])
            assertEquals(3600L, exported.finishedSpanItems.single { it.name == "late" }.attributes[key])
        }
    }
}
