package observation

import arrow.core.raise.either
import http.Status
import http.case
import http.text
import http.transform
import invitations.Api
import invitations.ApiError
import invitations.ApiError.*
import invitations.apiError
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.opentelemetry.api.common.AttributeKey as OtelKey
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.*
import org.junit.jupiter.api.Test

private enum class Reason(val code: String) {
    Missing("missing_invitation"), InvalidAddress("bad_address"), Denied("denied")
}

private val reasons = ErrorClassifier.from("invitation.reason", Reason::code) { error: ApiError ->
    when (error) {
        is NotFound -> Reason.Missing
        is Invalid -> Reason.InvalidAddress
        Unauthorized -> Reason.Denied
    }
}

class ClassificationTest {
    @Test
    fun `the endpoint chooses the status without encoding a response`() {
        val lookup = Api.find.errors.classifyForServer()
        val required = lookup.failWhen { it == Status.NotFound }
        val absent = NotFound("private")
        assertEquals(Status.NotFound, lookup(absent).kind)
        assertFalse(lookup(absent).isFailure)
        assertTrue(required(absent).isFailure)
        assertEquals("422", lookup(Invalid(["private"])).label)
        assertEquals("401", lookup(Unauthorized).label)

        val unavailable = case(Status(503), text()).transform({ it }, { error("must never encode") })
        val storage = unavailable.classifyForServer().failWhen { it == Status.NotFound }
        assertTrue(storage("private").isFailure)
        assertEquals("503", storage("private").label)
    }

    @Test
    suspend fun `a domain classifier shares bounded labels and failure status across signals`() {
        val reader = InMemoryMetricReader.create()
        val spans = InMemorySpanExporter.create()
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(reader).build())
            .build()
        sdk.use {
            val otel = sdk.instruments("invitations")
            val required = reasons.failWhen { it == Reason.Missing }
                .withAttributes(AttributeKey.long("attempt").from { 2L })
            val deliver = Span("deliver", error = required)
            val rejected = Counter("delivery.rejections", dimension = required)
            context(otel.tracer, otel.meter) {
                val errors: List<ApiError> = [NotFound("private A"), NotFound("private B"), Invalid(["private C"])]
                for (error in errors) {
                    val result = either<ApiError, Unit> { deliver { raise(error) } }
                    assertSame(error, result.leftOrNull())
                    rejected.increment(error)
                }
            }
            val key = OtelKey.stringKey("invitation.reason")
            val type = OtelKey.stringKey("error.type")
            val points = reader.collectAllMetrics().single { it.name == rejected.name }.longSumData.points
            assertEquals(2, points.size)
            val failed = points.single { it.attributes[key] == "missing_invitation" }
            val expected = points.single { it.attributes[key] == "bad_address" }
            assertEquals(2L, failed.value)
            assertEquals("missing_invitation", failed.attributes[type])
            assertEquals(2, failed.attributes.size())
            assertEquals(1L, expected.value)
            assertNull(expected.attributes[type])
            assertEquals(1, expected.attributes.size())
            val finished = spans.finishedSpanItems
            assertEquals(3, finished.size)
            for (span in finished) {
                val point = points.single { it.attributes[key] == span.attributes[key] }
                assertEquals(point.attributes[type], span.attributes[type])
                assertEquals(if (point == failed) StatusCode.ERROR else StatusCode.UNSET, span.status.statusCode)
                assertEquals(2L, span.attributes[OtelKey.longKey("attempt")])
            }
        }
    }

    @Test
    fun `Micrometer only gets the declared status and never evaluates span fields`() {
        val errors = apiError.classifyForServer().withAttributes(
            AttributeKey.string("private").from { error("trace only") },
        )
        val rejected = Counter("rejected", dimension = errors)
        val registry = SimpleMeterRegistry()
        try {
            context(Micrometer(registry)) {
                repeat(100) { rejected.increment(NotFound("invitation $it")) }
                rejected.increment(Unauthorized)
            }
            assertEquals(2, registry.meters.size)
            assertEquals(100.0, registry.get("rejected").tag("api.error.status", "404").counter().count())
            assertEquals(1.0, registry.get("rejected").tag("api.error.status", "401").counter().count())
        } finally {
            registry.close()
        }
    }
}
