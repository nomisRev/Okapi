package observation

import arrow.core.raise.either
import arrow.core.raise.recover
import com.zaxxer.hikari.HikariDataSource
import invitations.Invitation
import invitations.Store
import invitations.query
import io.opentelemetry.api.trace.StatusCode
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
import kotlin.time.Instant
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.*
import org.junit.jupiter.api.Test

private enum class Fault { Delivery }
private data class Batch(val lifetime: Duration, val size: Int)
private val seconds = AttributeKey.long("invitation.lifetime.seconds").from(Duration::inWholeSeconds)
private val count = AttributeKey.long("batch.size")
private val batchFields = Attributes<Batch>(
    seconds.from(Batch::lifetime),
    count.from { it.size.toLong() },
)
private val send = Span("send reminders", batchFields)
private val sourceA = Span("invitation A")
private val sourceB = Span("invitation B")
private val workerSpan = Span("worker")
private val inspectSpan = Span("inspect")
private val batchSpan = Span("batch")

private class Sampling : Sampler {
    val atStart = mutableMapOf<String, Pair<OtelAttributes, List<LinkData>>>()

    override fun shouldSample(
        parentContext: Context, traceId: String, name: String, spanKind: SpanKind,
        attributes: OtelAttributes, parentLinks: List<LinkData>,
    ): SamplingResult {
        // The SDK can reuse the backing map when the running span adds result fields.
        atStart[name] = OtelAttributes.builder().putAll(attributes).build() to parentLinks.toList()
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
                val a = sourceA { currentSpanLink() }
                val b = sourceB { currentSpanLink() }
                workerSpan {
                    val parent = OtelSpan.current().spanContext
                    inspectSpan(links = [a]) {}
                    batchSpan(links = [a, b], parent = SpanParent.Root) {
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
            assertEquals(3600L, attributes[OtelKey.longKey("invitation.lifetime.seconds")])
            assertEquals(2L, attributes[OtelKey.longKey(count.name)])
            assertEquals(["invitation.lifetime.seconds", count.name], send.attributes.keys.map { it.name })
        }
    }

    @Test
    suspend fun `only inputs reach the sampler and only successful results are projected`() {
        val sampling = Sampling()
        val exported = InMemorySpanExporter.create()
        OpenTelemetrySdk.builder().setTracerProvider(
            SdkTracerProvider.builder().setSampler(sampling)
                .addSpanProcessor(SimpleSpanProcessor.create(exported)).build(),
        ).build().use { sdk ->
            val create = Span("create", attributes = seconds, result = batchFields)
            val find = Span("find", result = batchFields.optional())
            val fail = Span("fail", result = batchFields)
            val duplicates: Set<String> = ["invitation.lifetime.seconds"]
            assertEquals(duplicates, create.duplicateKeys())
            val batch = Batch(2.hours, 42)
            context(sdk.instruments("invitations").tracer) {
                assertSame(batch, create(1.hours) { batch })
                assertNull(find { null })
                assertFailsWith<IllegalStateException> { fail { error("failed") } }
            }
            val key = OtelKey.longKey("invitation.lifetime.seconds")
            val size = OtelKey.longKey("batch.size")
            val initial = sampling.atStart.getValue("create").first
            assertEquals(3600L, initial[key])
            assertNull(initial[size])
            val finished = exported.finishedSpanItems.associateBy { it.name }
            assertEquals(7200L, finished.getValue("create").attributes[key])
            assertEquals(42L, finished.getValue("create").attributes[size])
            assertTrue(finished.getValue("find").attributes.isEmpty)
            assertTrue(finished.getValue("fail").attributes.isEmpty)
        }
    }

    @Test
    suspend fun `broken attribute projections leave the operation and its result intact`() {
        val exported = InMemorySpanExporter.create()
        OpenTelemetrySdk.builder().setTracerProvider(
            SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exported)).build(),
        ).build().use { sdk ->
            var projections = 0
            val broken = AttributeKey.string("invalid").from<Invitation> {
                projections++
                error(it.email)
            }
            val insert = Span("insert", result = broken)
            HikariDataSource().use { pool ->
                pool.jdbcUrl = "jdbc:h2:mem:projection"
                val db = Store(pool).apply { migrate() }
                context(sdk.instruments("invitations").tracer) {
                    val result = insert { db.create("private@example.org", "ada", Instant.fromEpochSeconds(123)) }
                    assertEquals(result, db.find(result.id))
                }
                val rows = pool.query { connection ->
                    connection.createStatement().use { statement ->
                        statement.executeQuery("select count(*) from invitation").use {
                            it.next()
                            it.getInt(1)
                        }
                    }
                }
                assertEquals(1, rows)
            }
            assertEquals(1, projections)
            assertEquals(StatusCode.UNSET, exported.finishedSpanItems.single().status.statusCode)
        }
    }

    @Test
    suspend fun `only typed errors leaving the block reach the span and retain their identity`() {
        val exported = InMemorySpanExporter.create()
        OpenTelemetrySdk.builder().setTracerProvider(
            SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exported)).build(),
        ).build().use { sdk ->
            val batch = Batch(1.hours, 42)
            val broken = AttributeKey.string("invalid").from<Batch> { error("private data") }
            val delivery = ErrorClassifier.from<Batch, Fault>("reason", { "delivery_failed" }) { Fault.Delivery }
                .failWhen { true }.withAttributes(batchFields)
            val brokenError = ErrorClassifier.from<Batch, Fault>("reason") { error("broken") }.withAttributes(broken)
            val send = Span("deliver", error = delivery, result = count)
            val reject = Span("reject", attributes = broken, error = brokenError)
            context(sdk.instruments("invitations").tracer) {
                val caught = either<Batch, Long> { send { raise(batch) } }
                assertSame(batch, caught.leftOrNull())
                assertSame(batch, either<Batch, Unit> { reject(batch) { raise(batch) } }.leftOrNull())
                val ok = either<Batch, Long> { send { recover<Batch, Long>({ raise(batch) }) { 7L } } }
                assertEquals(7L, ok.getOrNull())
                assertFailsWith<CancellationException> { either<Batch, Long> { send { throw CancellationException() } } }
                assertFailsWith<IllegalStateException> { either<Batch, Long> { send { error("store") } } }
            }
            val spans = exported.finishedSpanItems
            assertEquals([StatusCode.ERROR, StatusCode.UNSET, StatusCode.UNSET, StatusCode.UNSET, StatusCode.ERROR],
                spans.map { it.status.statusCode })
            assertEquals(42L, spans[0].attributes[OtelKey.longKey(count.name)])
            assertEquals("delivery_failed", spans[0].attributes[OtelKey.stringKey("error.type")])
            assertTrue(spans[1].attributes.isEmpty)
            assertEquals(7L, spans[2].attributes[OtelKey.longKey(count.name)])
            assertEquals(1, spans[2].attributes.size())
            assertTrue(spans.drop(3).all { it.attributes.isEmpty })
        }
    }

    @Test
    suspend fun `overlapping groups expose duplicate names and the last assignment wins`() {
        val exported = InMemorySpanExporter.create()
        OpenTelemetrySdk.builder().setTracerProvider(
            SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exported)).build(),
        ).build().use { sdk ->
            val corrected = AttributeKey.long("batch.size").from<Batch> { it.size.toLong() + 1 }
            val measure = Span("measure", Attributes(batchFields, corrected))
            val duplicates: Set<String> = ["batch.size"]
            assertEquals(duplicates, measure.duplicateKeys())
            context(sdk.instruments("invitations").tracer) {
                measure(Batch(1.hours, 2)) {}
            }
            val recorded = exported.finishedSpanItems.single().attributes
            assertEquals(2, recorded.size())
            assertEquals(3L, recorded[OtelKey.longKey("batch.size")])
        }
    }
}
