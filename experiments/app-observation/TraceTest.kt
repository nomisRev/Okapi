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
import kotlinx.coroutines.flow.*
import org.junit.jupiter.api.Test

private val read = Endpoint(GET, "invitations" / Path.int("id"), ok(text()))
private val readInvitation = Span("read invitation", AttributeKey.long("test.request").from(Int::toLong))
private val select = Span("select")
private val purge = Span("purge")
private val handler = Span("handler")
private val applicationJob = Span("application job")
private val requestJob = Span("request job")
private val failed = Span("failed")
private val cancelled = Span("cancelled")

private val reads = Counter("invitations.read")

context(_: Tracer, _: Meter)
private fun invitations(both: CompletableDeferred<Unit>): Routes {
    return [
        read.server { id ->
            readInvitation(id) {
                if (id == 1) both.await() else both.complete(Unit)
                val child = OtelSpan.current().spanContext.spanId
                withContext(Dispatchers.IO) {
                    assertEquals(child, OtelSpan.current().spanContext.spanId)
                    select { reads.increment() }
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
            val app = application(sdk.instruments("invitations")) {
                server.launch { purge { } }.join()
                builds++
                invitations(both)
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
            val app = application(sdk.instruments("invitations")) {
                [
                    read.server {
                        handler {
                            server.launch { applicationJob { } }.join()
                            coroutineScope {
                                launch { requestJob { } }
                            }
                            "done"
                        }
                    },
                ]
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
    suspend fun `a shared flow belongs to the server and cancelling a child leaves it running`() {
        val stopped = CompletableDeferred<Unit>()
        val app = application {
            val shared = flow {
                try {
                    emit("shared")
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }.shareIn(server, SharingStarted.Eagerly, replay = 1)
            server.launch { awaitCancellation() }.cancelAndJoin()
            [read.server { shared.first() }]
        }
        app.test {
            withTimeout(5_000) { assertEquals("shared", read(1)) }
            assertFalse(stopped.isCompleted)
        }
        assertTrue(stopped.isCompleted)
    }

    @Test
    suspend fun `a failed worker leaves siblings running and fails the test after shutdown`() {
        var closed = false
        val app = application {
            arrow.fx.coroutines.resource.context.install({ Unit }) { _, _ -> closed = true }
            server.launch(Dispatchers.Default) { error("worker") }.join()
            val sibling = server.async { "available" }
            [read.server { sibling.await() }]
        }
        val failure = assertFailsWith<IllegalStateException> {
            app.test { assertEquals("available", read(1)) }
        }
        assertTrue(closed)
        assertEquals("worker", failure.message)
    }

    @Test
    suspend fun `a worker failure during shutdown preserves the original test failure`() {
        val app = application {
            server.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    error("cleanup")
                }
            }
            []
        }
        val failure = assertFailsWith<AssertionError> { app.test { fail("primary") } }
        assertEquals("primary", failure.message)
        assertTrue(failure.suppressedExceptions.any { it.message == "cleanup" })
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
                    server.launch(Dispatchers.IO + CoroutineName("refresh")) {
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
            val app = application(sdk.instruments("invitations")) {
                [
                    read.server {
                        val parent = OtelSpan.current().spanContext
                        assertFailsWith<IllegalStateException> { failed { error("failed") } }
                        assertEquals(parent, OtelSpan.current().spanContext)
                        assertFailsWith<CancellationException> { cancelled { throw CancellationException() } }
                        assertEquals(parent, OtelSpan.current().spanContext)
                        "done"
                    },
                ]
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
