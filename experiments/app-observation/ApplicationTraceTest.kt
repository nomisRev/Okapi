package observation

import arrow.core.raise.either
import arrow.core.raise.recover
import arrow.fx.coroutines.resourceScope
import http.*
import http.Method.GET
import http.netty.nettyClient
import http.netty.nettyServer
import invitations.*
import invitations.ApiError.NotFound
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import org.junit.jupiter.api.Test

class ApplicationTraceTest {
    @Test
    suspend fun `a failed invitation check shows the rejection without an SDK`() {
        val settings = Settings("jdbc:h2:mem:trace", "https://id.example.com", 1.days)
        val application = app(settings)
        assertSame(Telemetry.None, application.instruments.http)
        assertSame(Tracer.None, application.instruments.tracer)
        assertSame(Meter.None, application.instruments.meter)
        val failure = assertFailsWith<AssertionError> {
            application.test {
                assertNotNull(either { Api.find(42) }.getOrNull(), "Expected an invitation")
            }
        }
        assertContains(failure.message!!, "Expected an invitation")
        assertEquals(
            """
            HTTP test trace
              #1 SERVER GET /invitations/{id} → 404 not_found
              #2 SPAN find invitation [parent #1]
            """.trimIndent(),
            failure.suppressedExceptions.single().message,
        )
    }

    @Test
    suspend fun `a recovered typed miss and its upstream call explain a successful fallback`() {
        val lookup = Endpoint(GET, "lookup", ok(text()), apiError)
        val read = Span("read", error = apiError)
        val app = application {
            val upstream = contextOf<HttpClient>()
            [
                lookup.server {
                    recover<ApiError, String>({
                        read { context(upstream) { Api.find(42) }.email }
                    }) { "fallback" }
                },
            ]
        }
        val issuer = routes(Api.find.server { raise(NotFound("private")) })
        val failure = assertFailsWith<AssertionError> {
            app.test(upstream = issuer) {
                assertEquals("fallback", either { lookup() }.getOrNull())
                fail("wanted a stored invitation")
            }
        }
        assertContains(failure.message!!, "wanted a stored invitation")
        assertEquals(
            """
            HTTP test trace
              #1 SERVER GET /lookup → 200
              #2 SPAN read → typed error [parent #1]
              #3 CLIENT GET /invitations/{id} → 404 [parent #2]
            """.trimIndent(),
            failure.suppressedExceptions.single().message,
        )
    }

    @Test
    suspend fun `the test recorder coexists with an explicitly configured exporter`() {
        val spans = InMemorySpanExporter.create()
        OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .build().use { sdk ->
                val load = Span("load")
                val app = application(sdk.instruments("example")) {
                    [Api.find.server { load { raise(NotFound("private")) } }]
                }
                val failure = assertFailsWith<AssertionError> {
                    app.test {
                        either { Api.find(17) }
                        fail("deliberate")
                    }
                }
                assertContains(failure.suppressedExceptions.single().message!!, "404 not_found")
                val exported = spans.finishedSpanItems.single { it.name == "load" }
                val reason = io.opentelemetry.api.common.AttributeKey.stringKey("api.error.reason")
                assertEquals("not_found", exported.attributes[reason])
            }
    }

    @Test
    suspend fun `a real Netty client reports only what crossed the client boundary`() {
        resourceScope {
            val handler = routes(Api.find.server { raise(NotFound("private")) })
            val server = nettyServer(handler, host = "127.0.0.1")
            val client = nettyClient("http://127.0.0.1:${server.port}")
            val failure = assertFailsWith<AssertionError> {
                client.test {
                    assertEquals(NotFound("private"), either { Api.find(17) }.leftOrNull())
                    fail("deliberate")
                }
            }
            assertEquals("HTTP test trace\n  #1 CLIENT GET /invitations/{id} → 404", failure.suppressedExceptions.single().message)
        }
    }
}
