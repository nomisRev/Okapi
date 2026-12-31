package invitations

import http.Endpoint
import http.HttpClient
import http.Method.GET
import http.Method.HEAD
import http.Operation
import http.Path
import http.Request
import http.Response
import http.Telemetry
import http.app.applicationScope
import http.client
import http.div
import http.invoke
import http.json
import http.lines
import http.micrometer.telemetry
import http.netty.nettyClient
import http.netty.nettyServer
import http.ok
import http.otel.telemetry
import http.plus
import http.routes
import http.server
import http.text
import http.toByteString
import http.with
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.extension.kotlin.getOpenTelemetryContext
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.time.measureTime
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking

/**
 * The life of an exchange, which `http` writes once for every telemetry. These are the probes of the second review,
 * as assertions: each failed on the telemetry that wrapped the exchange itself.
 */
class LifeTest {
    private val finished = InMemorySpanExporter.create()
    private val otel = OpenTelemetrySdk.builder()
        .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(finished)).build())
        .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
        .build()
    private val meters = SimpleMeterRegistry()
    private val telemetry = otel.telemetry() + meters.telemetry()

    private val count = Endpoint(GET, "count" / Path.int("upTo"), ok(json.lines<Int>())) { upTo -> upTo }
    private val boom = Endpoint(GET, "boom", ok(text()))

    private fun spans() = finished.finishedSpanItems.map { span ->
        val status = span.attributes.asMap().mapKeys { it.key.key }["http.response.status_code"]
        "${span.kind} '${span.name}' ${span.status.statusCode} $status"
    }

    private fun timers(name: String) = meters.meters.filter { it.id.name == name }
        .map { it.id.tags.filter { tag -> tag.key != "outcome" }.joinToString(" ") { tag -> "${tag.key}=${tag.value}" } }

    @Test
    fun `the producer of a stream runs in the span of its request`() = runBlocking {
        var inHandler: String? = null
        var inStream: String? = null
        var onThread: String? = null
        val handler = routes([
            count.server { upTo ->
                inHandler = Span.fromContext(currentCoroutineContext().getOpenTelemetryContext()).spanContext.spanId
                flow {
                    inStream = Span.fromContext(currentCoroutineContext().getOpenTelemetryContext()).spanContext.spanId
                    onThread = Span.current().spanContext.spanId
                    repeat(upTo) { emit(it) }
                }
            },
        ]).with(telemetry)
        handler(Request(GET, ["count", "3"])).body.toByteString()
        println("LIFE stream: handler $inHandler, producer $inStream, its thread $onThread; ${spans()}")
        assertNotEquals("0000000000000000", inHandler)
        assertEquals(inHandler, inStream)
        assertEquals(inHandler, onThread)
        assertEquals(["SERVER 'GET /count/{upTo}' UNSET 200"], spans())
    }

    @Test
    fun `on Netty a stream that is not sent ends and a handler that throws is a 500`() = runBlocking {
        applicationScope {
            val server = serve {
                nettyServer(routes([count.server { upTo -> flow { repeat(upTo) { emit(it) } } }, boom.server { error("boom") }]).with(telemetry), port = null)
            }
            val http = nettyClient("http://localhost:${server.port.number}")
            http(Request(HEAD, ["count", "3"]))
            delay(300)
            println("LIFE HEAD of a stream: ${spans()} ${timers("http.server.requests")}")
            assertEquals(["SERVER 'HEAD /count/{upTo}' UNSET 200"], spans())
            assertEquals(["exception=none method=HEAD status=200 uri=/count/{upTo}"], timers("http.server.requests"))
            finished.reset()

            assertEquals(500, http(Request(GET, ["boom"])).status.code)
            delay(200)
            println("LIFE a handler that throws: ${spans()} ${timers("http.server.requests").filter { "boom" in it }}")
            assertEquals(["SERVER 'GET /boom' ERROR 500"], spans())
            assertEquals(["exception=IllegalStateException method=GET status=500 uri=/boom"], timers("http.server.requests").filter { "boom" in it })
        }
    }

    @Test
    fun `a client of a stream is told its endpoint and a reader that leaves is no failure`() = runBlocking {
        val http = HttpClient(routes([count.server { upTo -> flow { repeat(upTo) { emit(it) } } }])).with(telemetry)

        count.client(http)(3) { numbers -> numbers.collect { } }
        assertEquals(["CLIENT 'GET /count/{upTo}' UNSET 200"], spans())
        finished.reset()

        context(http) { count(3) { numbers -> numbers.first() } }
        assertEquals(["CLIENT 'GET /count/{upTo}' UNSET 200"], spans())
        finished.reset()

        context(http) { count(3) { _ -> "not read" } }
        assertEquals(["CLIENT 'GET /count/{upTo}' UNSET 200"], spans())
        println("LIFE client of a stream: ${timers("http.client.requests")}")
        assertEquals(["exception=none method=GET status=200 uri=/count/{upTo}"], timers("http.client.requests"))
    }

    @Test
    fun `what being told costs`() = runBlocking {
        val told = object : Telemetry {
            override suspend fun server(request: Request): Telemetry.Exchange = object : Telemetry.Exchange {
                override fun routed(operation: Operation) {}
                override fun end(response: Response?, failure: Throwable?) {}
            }
        }
        val all = (1..200).map { n -> Endpoint(GET, "r$n" / Path.int("id"), ok(text())) { id -> id }.server { "x" } }
        val plainly = routes(all)
        val heard = routes(all).with(told)
        val request = Request(GET, ["r200", "7"])
        repeat(3) {
            repeat(200_000) { plainly(request) }
            repeat(200_000) { heard(request) }
        }
        val a = measureTime { repeat(1_000_000) { plainly(request) } }
        val b = measureTime { repeat(1_000_000) { heard(request) } }
        println("LIFE cost, 200 routes, 1M requests of the last one, a crude loop: plain ${a.inWholeNanoseconds / 1_000_000} ns each, told ${b.inWholeNanoseconds / 1_000_000} ns each")
    }
}
