package observation

import http.*
import http.Method.GET
import io.opentelemetry.api.common.AttributeKey as OtelKey
import io.opentelemetry.api.trace.Span as OtelSpan
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.*
import kotlinx.coroutines.*
import org.junit.jupiter.api.Test

private val read = Endpoint(GET, "invitations" / Path.int("id"), ok(text()))
private val number = AttributeKey.long("test.request")

context(_: Tracer, meter: Meter)
private fun invitations(both: CompletableDeferred<Unit>): Routes {
    val reads = meter.counter("invitations.read")
    return [
        read.server { id ->
            span("read invitation") { work ->
                work[number] = id.toLong()
                if (id == 1) both.await() else both.complete(Unit)
                val child = OtelSpan.current().spanContext.spanId
                withContext(Dispatchers.IO) {
                    assertEquals(child, OtelSpan.current().spanContext.spanId)
                    span("select") { reads.increment() }
                    assertEquals(child, OtelSpan.current().spanContext.spanId)
                }
                "invitation $id"
            }
        },
    ]
}

class TraceTest {
    @Test
    suspend fun `one route built once with two overlapping callers and a background job`() {
        val spans = InMemorySpanExporter.create()
        val metrics = InMemoryMetricReader.create()
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(metrics).build())
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build()

        sdk.use {
            val both = CompletableDeferred<Unit>()
            var builds = 0
            val app = application {
                observed(sdk) {
                    background { span("purge") { } }.join()
                    builds++
                    invitations(both)
                }
            }

            app.test {
                val api = contextOf<HttpClient>()
                suspend fun call(id: Int) {
                    val parent = "00-${id.toString().repeat(32)}-${id.toString().repeat(16)}-01"
                    val response = api(Request(GET, ["invitations", "$id"], headers = ["traceparent" to parent]))
                    assertEquals("invitation $id", response.body.decodeToString())
                    assertFalse(OtelSpan.current().spanContext.isValid)
                }
                withTimeout(5_000) {
                    launch(start = CoroutineStart.UNDISPATCHED) { call(1) }
                    call(2)
                }
                assertEquals(Status.NotFound, api(Request(GET, ["missing"])).status)
            }

            val finished = spans.finishedSpanItems
            assertEquals(1, builds)
            assertEquals(8, finished.size)
            assertFalse(finished.single { it.name == "purge" }.parentSpanContext.isValid)
            for (id in 1..2) {
                val trace = finished.filter { it.traceId == id.toString().repeat(32) }
                val request = trace.single { it.kind == SpanKind.SERVER }
                val handler = trace.single { it.name == "read invitation" }
                val select = trace.single { it.name == "select" }
                assertEquals("GET /invitations/{id}", request.name)
                assertEquals(id.toString().repeat(16), request.parentSpanId)
                assertEquals(request.spanId, handler.parentSpanId)
                assertEquals(id.toLong(), handler.attributes[OtelKey.longKey("test.request")])
                assertEquals(handler.spanId, select.parentSpanId)
            }
            val total = metrics.collectAllMetrics().single { it.name == "invitations.read" }
            assertEquals(2L, total.longSumData.points.single().value)
        }
    }

    @Test
    suspend fun `an explicit application job and a structured child have different parents`() {
        val spans = InMemorySpanExporter.create()
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .build()
        sdk.use {
            val app = application {
                observed(sdk) {
                    [
                        read.server {
                            span("handler") {
                                background { span("application job") { } }.join()
                                coroutineScope {
                                    launch { span("request job") { } }
                                }
                                "done"
                            }
                        },
                    ]
                }
            }
            app.test { assertEquals("done", read(1)) }
            val finished = spans.finishedSpanItems
            val handler = finished.single { it.name == "handler" }
            assertEquals(handler.spanId, finished.single { it.name == "request job" }.parentSpanId)
            assertFalse(finished.single { it.name == "application job" }.parentSpanContext.isValid)
            assertTrue(finished.indexOfFirst { it.name == "request job" } < finished.indexOf(handler))
        }
    }

    @Test
    suspend fun `background rejects a job before launch`() {
        val app = application {
            assertFailsWith<IllegalArgumentException> { background(currentCoroutineContext()) {} }
            assertFailsWith<IllegalArgumentException> { background(CoroutineName("purge") + NonCancellable) {} }
            []
        }
        app.test {}
    }

    @Test
    suspend fun `request cancellation stops its children and shutdown stops the application job before release`() {
        val log = mutableListOf<String>()
        val running = CompletableDeferred<CoroutineContext>()
        val childStarted = CompletableDeferred<Unit>()
        val app = application {
            arrow.fx.coroutines.resource.context.install({ "store" }) { value, _ -> log += "closed $value" }
            [
                read.server {
                    background(Dispatchers.IO + CoroutineName("refresh")) {
                        try {
                            running.complete(currentCoroutineContext())
                            awaitCancellation()
                        } finally {
                            log += "application stopped"
                        }
                    }
                    coroutineScope {
                        launch {
                            try {
                                childStarted.complete(Unit)
                                awaitCancellation()
                            } finally {
                                log += "request child stopped"
                            }
                        }
                    }
                    "unreachable"
                },
            ]
        }
        app.test {
            withTimeout(5_000) {
                val request = async { read(1) }
                val refresh = running.await()
                assertSame(Dispatchers.IO, refresh[ContinuationInterceptor])
                assertEquals("refresh", refresh[CoroutineName]?.name)
                childStarted.await()
                request.cancelAndJoin()
                assertTrue(refresh.job.isActive)
                assertEquals(["request child stopped"], log)
            }
        }
        assertEquals(["request child stopped", "application stopped", "closed store"], log)
    }

    @Test
    suspend fun `failure and cancellation both restore the parent and only failure sets error`() {
        val spans = InMemorySpanExporter.create()
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .build()
        sdk.use {
            val app = application {
                observed(sdk) {
                    [
                        read.server {
                            val parent = OtelSpan.current().spanContext
                            assertFailsWith<IllegalStateException> { span("failed") { error("failed") } }
                            assertEquals(parent, OtelSpan.current().spanContext)
                            assertFailsWith<CancellationException> { span("cancelled") { throw CancellationException() } }
                            assertEquals(parent, OtelSpan.current().spanContext)
                            "done"
                        },
                    ]
                }
            }
            app.test { assertEquals("done", read(1)) }
            val finished = spans.finishedSpanItems
            assertEquals(3, finished.size)
            assertEquals("ERROR", finished.single { it.name == "failed" }.status.statusCode.name)
            assertEquals("UNSET", finished.single { it.name == "cancelled" }.status.statusCode.name)
        }
    }

    @Test
    suspend fun `without instrumentation a feature can still be tested directly`() {
        val api = context(Tracer.None, Meter.None) { invitations(CompletableDeferred(Unit)) }
        api.test { assertEquals("invitation 1", read(1)) }
    }

    @Test
    suspend fun `a single route through its endpoint`() {
        val route = read.server { id -> "invitation $id" }
        route.test { assertEquals("invitation 42", read(42)) }
    }
}
