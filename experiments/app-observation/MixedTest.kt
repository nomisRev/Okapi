package observation

import arrow.core.raise.either
import arrow.core.raise.recover
import http.*
import http.Method.GET
import invitations.*
import invitations.ApiError.*
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.opentelemetry.api.common.AttributeKey as OtelKey
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.*
import org.junit.jupiter.api.Test

private enum class LookupReason(val code: String) {
    Absent("missing"), Denied("denied"), InvalidInput("invalid")
}

private val reasons = ErrorClassifier.from<ApiError, LookupReason>("invitation.reason", LookupReason::code) {
    when (it) {
        is NotFound -> LookupReason.Absent
        is Invalid -> LookupReason.InvalidInput
        Unauthorized -> LookupReason.Denied
    }
}
private val lookup = Endpoint(GET, "lookup", ok(text()), apiError)
private val read = Span("read", error = reasons)
private val misses = Counter("invitation.misses", dimension = reasons)

context(_: Tracer, _: Meter, upstream: HttpClient)
private fun lookupRoute() = lookup.server {
    recover<ApiError, String>({
        read { context(upstream) { Api.find(42) }.email }
    }) { error ->
        if (error !is NotFound) raise(error)
        misses.increment(error)
        "fallback"
    }
}

class MixedTest {
    @Test
    suspend fun `one server and one client exchange each reach the chosen tracer and registry once`() {
        val spans = InMemorySpanExporter.create()
        val metrics = InMemoryMetricReader.create()
        val registry = PrometheusMeterRegistry(PrometheusConfig.DEFAULT)
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(metrics).build())
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build()
        try {
            val app = application(tracing = sdk.tracing("invitations"), metrics = registry.metrics()) {
                [lookupRoute()]
            }
            var propagated: String? = null
            val remote = routes(Api.find.server { raise(NotFound("private")) })
            val trace = app.record(upstream = { request ->
                propagated = request.headers["traceparent"]
                remote(request)
            }) {
                assertEquals("fallback", either { lookup() }.getOrNull())
            }
            val incoming = trace.server(lookup).single()
            val work = trace.spans(read).single()
            val outgoing = trace.client(Api.find).single()
            assertEquals(Status.Ok, incoming.status)
            assertNull(incoming.reason)
            assertEquals(incoming.id, work.parent)
            assertTrue(work.raised(NotFound::class))
            assertFalse(work.raised(Invalid::class))
            assertEquals(work.id, outgoing.parent)
            assertEquals(Status.NotFound, outgoing.status)
            assertTrue(trace.spans(Span("read")).isEmpty())

            val exported = spans.finishedSpanItems
            assertEquals(3, exported.size)
            val server = exported.single { it.kind == SpanKind.SERVER }
            val child = exported.single { it.kind == SpanKind.INTERNAL }
            val client = exported.single { it.kind == SpanKind.CLIENT }
            assertEquals(server.spanId, child.parentSpanId)
            assertEquals(child.spanId, client.parentSpanId)
            assertTrue(assertNotNull(propagated).startsWith("00-${server.traceId}-${client.spanId}-"))
            assertEquals(StatusCode.UNSET, server.status.statusCode)
            assertEquals(StatusCode.UNSET, child.status.statusCode)
            assertEquals(StatusCode.ERROR, client.status.statusCode)
            assertEquals("missing", child.attributes[OtelKey.stringKey("invitation.reason")])
            assertNull(child.attributes[OtelKey.stringKey("api.error.status")])
            assertTrue(metrics.collectAllMetrics().isEmpty())

            val scrape = registry.scrape()
            assertContains(scrape, """invitation_misses_total{invitation_reason="missing"} 1.0""")
            assertFalse(scrape.contains("private"))
            for (side in ["server", "client"]) {
                val line = scrape.lines().single { it.startsWith("http_${side}_requests_seconds_count{") }
                val status = if (side == "server") 200 else 404
                assertContains(line, "status=\"$status\"")
                assertTrue(line.endsWith(" 1"))
            }
        } finally {
            sdk.close()
            registry.close()
        }
    }
}
