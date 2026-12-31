package invitations

import arrow.core.raise.either
import http.Endpoint
import http.Headers
import http.HttpClient
import http.HttpHandler
import http.Method.GET
import http.Method.POST
import http.Middleware
import http.Response
import http.Status
import http.with
import http.Request
import http.Telemetry
import http.app.applicationScope
import http.app.observed
import http.invoke
import http.json
import http.micrometer.telemetry
import http.ok
import http.otel.telemetry
import http.plus
import http.routes
import http.server
import invitations.ApiError.NotFound
import invitations.ApiError.Unauthorized
import io.github.nomisrev.config.Secret
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.SigningKey
import io.github.nomisrev.jwt.jwkSet
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler
import io.micrometer.observation.ObservationHandler
import io.micrometer.observation.ObservationRegistry
import io.micrometer.observation.transport.ReceiverContext
import io.micrometer.observation.transport.SenderContext
import io.micrometer.tracing.handler.DefaultTracingObservationHandler
import io.micrometer.tracing.handler.PropagatingReceiverTracingObservationHandler
import io.micrometer.tracing.handler.PropagatingSenderTracingObservationHandler
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext
import io.micrometer.tracing.otel.bridge.OtelPropagator
import io.micrometer.tracing.otel.bridge.OtelTracer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator
import io.opentelemetry.context.Context
import io.opentelemetry.context.propagation.ContextPropagators
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.instrumentation.jdbc.datasource.JdbcTelemetry
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

class Moved(var at: Instant) : Clock {
    override fun now(): Instant = at
}

class AppTest {
    private fun issuer(key: SigningKey): HttpHandler = routes(Endpoint(GET, ".well-known/jwks.json", ok(json<JsonObject>())).server { jwkSet(key) })
    private val clock = Moved(Instant.parse("2026-12-24T12:00:00Z"))

    private fun config(database: String) = Settings(
        Database("jdbc:h2:mem:$database;DB_CLOSE_DELAY=-1", "sa", Secret("secret"), connections = 2),
        Tokens("https://id.example.com", "invitations"),
        lifetime = 1.hours,
        purge = 1.minutes,
    )

    private suspend fun token(key: SigningKey) = Jwt.sign(Access("https://id.example.com", "invitations", "ada", (clock.now() + 2.hours).epochSeconds), key, type = "at+jwt")

    @Test
    fun `an invitation and a token end by the clock that the application was given`() = runTest {
        val config = config("clock")
        val key = SigningKey.generate(Algorithm.ES256, kid = "test")
        val issuer = issuer(key)
        applicationScope {
            // The application of `main`, given an issuer in memory as its client, a clock that the test moves, and nobody to tell.
            val api = context(HttpClient(issuer), clock, Telemetry.None) { HttpClient(routes(invitations(config, hikari(config.database)))) }
            val token = token(key)

            context(api.with(bearer) { token }) {
                val made = either { Api.invite(Invite("grace@example.com")) }.getOrNull()!!
                assertEquals(Invitation(made.id, "grace@example.com", invitedBy = "ada", expires = clock.now() + 1.hours), made)
                assertEquals(made, either { Api.find(made.id) }.getOrNull())

                // A bit more than an hour later the job has purged it. This `delay` is the virtual time of the test, as the job's is.
                clock.at += 61.minutes
                delay(1.minutes)
                eventually { assertEquals(NotFound("invitation ${made.id}"), either { Api.find(made.id) }.leftOrNull()) }

                // The token was for two hours, and it ends by the same clock.
                clock.at += 1.hours
                assertEquals(Unauthorized, either { Api.invite(Invite("barbara@example.com")) }.leftOrNull())
            }
        }
    }

    @Test
    fun `a call and the request that it becomes and its statement are one trace`() = runTest {
        val config = config("trace")
        val key = SigningKey.generate(Algorithm.ES256, kid = "test")
        val issuer = issuer(key)
        val finished = InMemorySpanExporter.create()
        val measured = InMemoryMetricReader.create()
        val otel = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(finished)).build())
            .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(measured).build())
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build()
        val meters = SimpleMeterRegistry()
        val telemetry = otel.telemetry() + meters.telemetry()
        val arrived = ArrayList<Headers>()

        applicationScope {
            // As `main` does it.
            val pool = JdbcTelemetry.create(otel).wrap(hikari(config.database) { metricRegistry = meters })
            val server: HttpHandler = context(HttpClient(issuer), clock) {
                observed(telemetry) { routes(invitations(config, pool)) }
            }
            // A network between the two: the server is told nothing but the headers. Its coroutine has no span of the caller.
            val wire: HttpHandler = { request ->
                arrived += request.headers
                withContext(Context.root().asContextElement()) { server(request) }
            }
            val api = HttpClient(wire).with(telemetry)
            val token = token(key)

            context(api.with(bearer) { token }) {
                telemetry.span("a test") {
                    val made = either { Api.invite(Invite("grace@example.com")) }.getOrNull()!!
                    assertEquals(made, either { Api.find(made.id) }.getOrNull())
                }
                api(Request(GET, ["nothing", "here"]))
            }
            // Hikari takes its meters away when the pool is closed, so they are read while it is open.
            assertEquals(2.0, meters.get("hikaricp.connections.max").gauge().value())
            println(meters.meters.map { it.id.name }.distinct().sorted())
        }

        val spans = finished.finishedSpanItems
        println(tree(spans))

        val test = spans.single { it.name == "a test" }
        val call = spans.single { it.kind == SpanKind.CLIENT && it.name == "GET /invitations/{id}" }
        val request = spans.single { it.kind == SpanKind.SERVER && it.name == "GET /invitations/{id}" }
        val statement = spans.single { it.parentSpanId == request.spanId }
        assertEquals(test.spanId, call.parentSpanId)
        // The server found its caller in the header, and in nothing else.
        assertEquals(call.spanId, request.parentSpanId)
        assertTrue(arrived.any { it["traceparent"].orEmpty().startsWith("00-${call.traceId}-${call.spanId}-") })
        // The statement ran on a thread of Dispatchers.IO, and JDBC knows no coroutine: it found the request on that thread.
        assertEquals(test.traceId, statement.traceId)
        assertEquals("SELECT", statement.attributes[AttributeKey.stringKey("db.operation.name")] ?: statement.name.substringBefore(' '))

        // Micrometer: bounded tags, and one fixed tag for a request that no route answers.
        assertEquals(1, meters.get("http.server.requests").tags("uri", "/invitations/{id}", "status", "200").timer().count())
        assertEquals(1, meters.get("http.server.requests").tags("uri", "NOT_FOUND", "status", "404").timer().count())
        assertEquals(1, meters.get("http.client.requests").tags("uri", "/invitations/{id}").timer().count())

        // OpenTelemetry measured the same exchanges by itself, under the names of its conventions.
        val names = measured.collectAllMetrics().map { it.name }
        println(names.sorted())
        assertTrue("http.server.request.duration" in names && "http.client.request.duration" in names)
    }

    @Test
    fun `the same exchanges as observations of Micrometer`() = runTest {
        val config = config("observed")
        val key = SigningKey.generate(Algorithm.ES256, kid = "test")
        val issuer = issuer(key)
        val finished = InMemorySpanExporter.create()
        val otel = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(finished)).build())
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build()
        val meters = SimpleMeterRegistry()
        // What Spring Boot writes for its users: who is told of an observation.
        val tracer = OtelTracer(otel.getTracer("micrometer"), OtelCurrentTraceContext()) { }
        val propagator = OtelPropagator(otel.propagators, otel.getTracer("micrometer"))
        val observations = ObservationRegistry.create()
        observations.observationConfig()
            .observationHandler(DefaultMeterObservationHandler(meters))
            .observationHandler(
                ObservationHandler.FirstMatchingCompositeObservationHandler(
                    PropagatingReceiverTracingObservationHandler<ReceiverContext<*>>(tracer, propagator),
                    PropagatingSenderTracingObservationHandler<SenderContext<*>>(tracer, propagator),
                    DefaultTracingObservationHandler(tracer),
                )
            )
        val telemetry = observations.telemetry()
        val arrived = ArrayList<Headers>()

        applicationScope {
            val pool = JdbcTelemetry.create(otel).wrap(hikari(config.database) { metricRegistry = meters })
            val server: HttpHandler = context(HttpClient(issuer), clock) {
                observed(telemetry) { routes(invitations(config, pool)) }
            }
            // A network between the two: a coroutine of its own, which has nothing of the caller, on another thread.
            val wire: HttpHandler = { request ->
                arrived += request.headers
                CoroutineScope(Dispatchers.Default).async { server(request) }.await()
            }
            val api = HttpClient(wire).with(telemetry)
            val token = token(key)

            context(api.with(bearer) { token }) {
                telemetry.span("a test") {
                    val made = either { Api.invite(Invite("grace@example.com")) }.getOrNull()!!
                    assertEquals(made, either { Api.find(made.id) }.getOrNull())
                }
                api(Request(GET, ["nothing", "here"]))
            }
        }

        val spans = finished.finishedSpanItems
        println("OBSERVED\n" + tree(spans))
        val request = spans.single { it.kind == SpanKind.SERVER && it.name == "GET /invitations/{id}" }
        println("OBSERVED attributes of the request: " + request.attributes.asMap().map { "${it.key.key}=${it.value}" }.sorted())
        println("OBSERVED meters: " + meters.meters.map { it.id.name + it.id.tags.map { tag -> "${tag.key}=${tag.value}" } }.filter { it.startsWith("http") || it.startsWith("a test") }.sorted().joinToString("\n  ", "\n  "))

        val call = spans.single { it.kind == SpanKind.CLIENT && it.name == "GET /invitations/{id}" }
        val statement = spans.single { it.parentSpanId == request.spanId }
        assertEquals(call.spanId, request.parentSpanId)
        assertTrue(arrived.any { it["traceparent"].orEmpty().startsWith("00-${call.traceId}-${call.spanId}-") })
        assertEquals(request.traceId, statement.traceId)
        assertEquals(1, meters.get("http.server.requests").tags("uri", "/invitations/{id}", "status", "200").timer().count())
        assertEquals(1, meters.get("http.server.requests").tags("uri", "NOT_FOUND", "status", "404").timer().count())
        // The handler of this route read the keys of the issuer, from a router in this process. That is no route of this request.
        assertEquals(1, meters.get("http.server.requests").tags("uri", "/invitations", "status", "201").timer().count())
    }

    @Test
    fun `a request that a middleware answers is told as well`() = runTest {
        val config = config("middleware")
        val meters = SimpleMeterRegistry()
        val closed: Middleware = { next -> { request -> if (request.headers["X-Closed"] != null) Response(Status.Forbidden) else next(request) } }
        applicationScope {
            val server: HttpHandler = context(HttpClient { Response(Status.NotFound) }, clock) {
                observed(meters.telemetry()) { routes(invitations(config, hikari(config.database))).with(closed) }
            }
            server(Request(GET, ["invitations", "7"], headers = ["X-Closed" to "yes"]))
            server(Request(GET, ["invitations", "7"]))
            server(Request(GET, ["nothing"]))
            server(Request(POST, ["invitations", "7"]))
        }
        println("MIDDLEWARE " + meters.meters.map { it.id.name + it.id.tags.map { tag -> "${tag.key}=${tag.value}" } }.filter { it.startsWith("http") }.sorted().joinToString("\n  ", "\n  "))
        assertEquals(1, meters.get("http.server.requests").tags("uri", "UNKNOWN", "status", "403").timer().count())
        assertEquals(1, meters.get("http.server.requests").tags("uri", "/invitations/{id}", "status", "404").timer().count())
        assertEquals(1, meters.get("http.server.requests").tags("uri", "NOT_FOUND", "status", "404").timer().count())
        assertEquals(1, meters.get("http.server.requests").tags("uri", "UNKNOWN", "status", "405").timer().count())
    }
}

/** The spans as the traces that they are. */
private fun tree(spans: List<SpanData>): String = buildString {
    val ids = spans.map { it.spanId }.toSet()
    fun line(span: SpanData, depth: Int) {
        val route = span.attributes[AttributeKey.stringKey("http.route")]?.let { " route=$it" } ?: ""
        val status = span.attributes[AttributeKey.longKey("http.response.status_code")]?.let { " $it" } ?: ""
        appendLine("  ".repeat(depth) + "${span.kind} \"${span.name}\"$status$route")
        spans.filter { it.parentSpanId == span.spanId }.sortedBy { it.startEpochNanos }.forEach { line(it, depth + 1) }
    }
    spans.filter { it.parentSpanId !in ids }.sortedBy { it.startEpochNanos }.forEach { line(it, 0) }
}

/** The job deletes on a thread of the pool's callers, in real time: wait for it a little. */
private suspend fun eventually(check: suspend () -> Unit) {
    repeat(100) {
        try {
            return check()
        } catch (_: AssertionError) {
            withContext(Dispatchers.Default) { delay(20) }
        }
    }
    check()
}
