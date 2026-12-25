package observation

import arrow.core.raise.recover
import http.*
import http.Method.*
import invitations.*
import invitations.ApiError.NotFound
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.opentelemetry.api.common.AttributeKey as Key
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.*
import org.junit.jupiter.api.Test

private const val site = "https://app.example.org"
private val browser = Origin(site)
private val policy = apiError.classifyForServer()
private val lookup = Endpoint(GET, "lookup", ok(text()), apiError)
private val result = AttributeKey.string("example.result").from<String> { it }
private val input = AttributeKey.long("example.id").from<Int> { it.toLong() }
private val read = Span("read", error = policy)
private val readById = Span("readById", input, error = policy)
private val readResult = Span("readResult", error = policy, result = result)
private val fullRead = Span("fullRead", input, error = policy, result = result)
private val rejected = Counter("lookup.rejected", dimension = policy)

class MiddlewareTest {
    @Test
    suspend fun `four span shapes infer error and a counter shares its policy`() {
        val registry = SimpleMeterRegistry()
        try {
            val app = application(metrics = registry.metrics()) {
                [lookup.server {
                    recover<ApiError, String>({
                        fullRead(1) { readResult { readById(1) { read { raise(NotFound("private")) } } } }
                    }) { rejected.increment(it); "fallback" }
                }]
            }
            val trace = app.record {
                assertEquals(Status.Ok, contextOf<HttpClient>()(Request(GET, ["lookup"])).status)
            }
            assertTrue(trace.spans(read).single().raised(NotFound::class))
            assertTrue(trace.spans(readById).single().raised(NotFound::class))
            assertTrue(trace.spans(readResult).single().raised(NotFound::class))
            assertTrue(trace.spans(fullRead).single().raised(NotFound::class))
            assertEquals(1.0, registry.get("lookup.rejected").tag("api.error.status", "404").counter().count())
        } finally {
            registry.close()
        }
    }

    @Test
    suspend fun `one observer covers all requests and CORS wraps guard and routing`() {
        val spans = InMemorySpanExporter.create()
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .build()
        val registry = SimpleMeterRegistry()
        try {
            var hits = 0
            var builds = 0
            val order = mutableListOf<String>()
            fun named(name: String): Middleware = { next ->
                builds++
                { request ->
                    order += name + " in"
                    next(request).also { order += name + " out" }
                }
            }
            val app = application(tracing = sdk.tracing("demo"), metrics = registry.metrics()) {
                val api: Routes = [lookup.server { hits++; "yes" }]
                api.around { op -> assertSame(lookup, op); named("route") }
            }.with(named("outer"), cors(origins = [browser]), named("inner"), crossOriginProtection())
            val trace = app.record {
                val send = contextOf<HttpClient>()
                val preflight = Request(OPTIONS, ["lookup"], headers = ["Origin" to site, "Access-Control-Request-Method" to "GET"])
                val get = Request(GET, ["lookup"], headers = ["Origin" to site])
                assertEquals(204, send(preflight).status.code)
                assertEquals(["outer in", "outer out"], order)
                order.clear()
                assertEquals(403, send(preflight.copy(headers = ["Origin" to "https://evil.example.org", "Access-Control-Request-Method" to "GET"])).status.code)
                val guard = send(get.copy(method = POST))
                assertEquals(403, guard.status.code)
                assertEquals(site, guard.headers["Access-Control-Allow-Origin"])
                val missing = send(get.copy(path = ["unknown-private-path"]))
                assertEquals(404, missing.status.code)
                assertEquals(site, missing.headers["Access-Control-Allow-Origin"])
                assertEquals(405, send(Request(POST, ["lookup"])).status.code)
                order.clear()
                assertEquals(200, send(get).status.code)
                assertEquals(["outer in", "inner in", "route in", "route out", "inner out", "outer out"], order)
            }
            assertEquals(1, hits)
            assertEquals(3, builds)
            assertEquals([204, 403, 403, 404, 405], trace.unrouted().map { it.status?.code })
            assertEquals(200, trace.server(lookup).single().status?.code)
            val finished = spans.finishedSpanItems.filter { it.kind == SpanKind.SERVER }
            assertEquals(6, finished.size)
            assertEquals(1, finished.count { it.attributes[Key.stringKey("http.route")] == "/lookup" })
            val timers = registry.get("http.server.requests").timers()
            assertEquals(6L, timers.sumOf { it.count() })
            assertEquals(4L, timers.filter { it.id.getTag("uri") == "UNKNOWN" }.sumOf { it.count() })
            assertEquals(1L, timers.filter { it.id.getTag("uri") == "NOT_FOUND" }.sumOf { it.count() })
            assertEquals(1L, timers.filter { it.id.getTag("uri") == "/lookup" }.sumOf { it.count() })
        } finally {
            sdk.close()
            registry.close()
        }
    }

    @Test
    suspend fun `a route-specific middleware refusal should keep its route`() {
        val reject: Middleware = { _ -> { Response(Status.Forbidden) } }
        val app = application {
            [lookup.server { error("must not run") }.around { reject }]
        }
        val trace = app.record {
            assertEquals(403, contextOf<HttpClient>()(Request(GET, ["lookup"])).status.code)
        }
        assertEquals(1, trace.server(lookup).size)
        assertTrue(trace.unrouted().isEmpty())
    }

    @Test
    suspend fun `only the first match is reported even across nested route middleware`() {
        val events = mutableListOf<String>()
        val observer = object : Telemetry {
            override suspend fun server(request: Request) = object : Telemetry.Exchange {
                override fun routed(operation: Operation) {
                    assertSame(lookup, operation)
                    events += "routed"
                }
                override fun end(response: Response?, failure: Throwable?) {
                    events += "end"
                }
            }
        }
        fun note(name: String): Middleware = { next -> { request ->
            events += name
            next(request)
        } }
        val app = application(tracing = Tracing(Tracer.None, observer)) {
            [lookup.server { events += "handler"; "ok" }.around { note("inner") }.around { note("outer") }]
        }.with(note("first")).with(note("second"))
        app.test { assertEquals(200, contextOf<HttpClient>()(Request(GET, ["lookup"])).status.code) }
        assertEquals(["second", "first", "routed", "outer", "inner", "handler", "end"], events)
    }

    @Test
    suspend fun `configured middleware wraps the existing Hikari application without changing its setup`() {
        val config = Settings("jdbc:h2:mem:middleware", "https://id.example.org", kotlin.time.Duration.parse("1d"))
        val app = managed.monitored(config).with(cors(origins = [browser]), crossOriginProtection(trusted = [browser]))
        val trace = app.record {
            val send = contextOf<HttpClient>()
            val preflight = Request(OPTIONS, ["invitations"], headers = ["Origin" to site, "Access-Control-Request-Method" to "POST"])
            assertEquals(204, send(preflight).status.code)
            assertEquals(204, send(preflight.copy(path = ["nowhere"])).status.code)
            val actual = send(Request(POST, ["invitations"], headers = ["Origin" to site]))
            assertEquals(401, actual.status.code)
            assertEquals(site, actual.headers["Access-Control-Allow-Origin"])
        }
        assertEquals([204, 204], trace.unrouted().map { it.status?.code })
        assertEquals(401, trace.server(Api.invite).single().status?.code)
    }

    @Test
    suspend fun `choosing a classifier changes the fields even when the response is identical`() {
        val spans = InMemorySpanExporter.create()
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .build()
        sdk.use {
            val plain = Span("plain")
            val explicit = Span("status", error = Api.find.errors.classifyForServer())
            val named = Span("reason", error = Api.find.errors.reasons())
            application(sdk.instruments("demo")) {
                [Api.find.server { id ->
                    when (id) {
                        1 -> plain { raise(NotFound("private")) }
                        2 -> explicit { raise(NotFound("private")) }
                        else -> named { raise(NotFound("private")) }
                    }
                }]
            }.test {
                for (id in 1..3) {
                    assertEquals(404, contextOf<HttpClient>()(Request(GET, ["invitations", id.toString()])).status.code)
                }
            }
            val status = Key.stringKey("api.error.status")
            val reason = Key.stringKey("api.error.reason")
            fun attrs(name: String) = spans.finishedSpanItems.single { it.name == name }.attributes
            assertEquals("404", attrs("plain")[status])
            assertEquals("not_found", attrs("plain")[reason])
            assertEquals("404", attrs("status")[status])
            assertNull(attrs("status")[reason])
            assertNull(attrs("reason")[status])
            assertEquals("not_found", attrs("reason")[reason])
        }
    }
}
