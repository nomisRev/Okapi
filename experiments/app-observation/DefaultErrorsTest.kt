package observation

import arrow.core.raise.either
import arrow.core.raise.recover
import http.*
import http.Method.GET
import invitations.Api
import invitations.ApiError
import invitations.ApiError.*
import invitations.apiError
import io.opentelemetry.api.common.AttributeKey as OtelKey
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import kotlin.test.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test

private val reasonKey = OtelKey.stringKey("api.error.reason")
private val statusKey = OtelKey.stringKey("api.error.status")

private suspend fun recording(block: suspend (Instruments, InMemorySpanExporter) -> Unit) {
    val spans = InMemorySpanExporter.create()
    OpenTelemetrySdk.builder()
        .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
        .build().use { block(it.instruments("defaults"), spans) }
}

class DefaultErrorsTest {
    @Test
    suspend fun `only the active plain span gets a rejection across a dispatcher switch`() = recording { sdk, spans ->
        val outer = Span("outer")
        val load = Span("load")
        val required = Endpoint(GET, "required", ok(text()), case(Status(503), text()))
        application(sdk) {
            [
                Api.find.server {
                    outer {
                        load {
                            withContext(Dispatchers.IO) {
                                yield()
                                raise(Invalid(["private message"]))
                            }
                        }
                    }
                },
                required.server { load { raise("private message") } },
            ]
        }.test {
            assertEquals(Invalid(["private message"]), either { Api.find(1) }.leftOrNull())
            assertEquals("private message", either { required() }.leftOrNull())
        }
        val finished = spans.finishedSpanItems
        val invalid = finished.single { it.attributes[reasonKey] == "invalid" }
        assertEquals("load", invalid.name)
        assertEquals("422", invalid.attributes[statusKey])
        assertEquals(2, invalid.attributes.size())
        assertEquals(StatusCode.UNSET, invalid.status.statusCode)
        assertTrue(finished.single { it.name == "outer" }.attributes.isEmpty)
        val unavailable = finished.single { it.attributes[statusKey] == "503" }
        assertEquals("load", unavailable.name)
        assertNull(unavailable.attributes[reasonKey])
        assertEquals("503", unavailable.attributes[OtelKey.stringKey("error.type")])
        assertEquals(StatusCode.ERROR, unavailable.status.statusCode)
        assertTrue(finished.filter { it.kind == SpanKind.SERVER }.all { it.attributes[statusKey] == null })
    }

    @Test
    suspend fun `local recovery is invisible by default and explicit error fields override the endpoint`() =
        recording { sdk, spans ->
            val lookup = Endpoint(GET, "lookup", ok(text()), apiError)
            val plain = Span("plain")
            val explicit = Span("explicit", error = apiError.classifyForServer())
            val reason = AttributeKey.string("invitation.reason").from<ApiError> { "custom" }
            val custom = Span("custom", error = reason)
            val policy = apiError.classifyForServer().failWhen { it == Status.NotFound }
            val deliver = Span("deliver", error = policy)
            application(sdk) {
                [
                    lookup.server {
                        recover<ApiError, String>({ plain { raise(NotFound("local")) } }) {
                            recover<ApiError, String>({ explicit { raise(NotFound("local")) } }) { "fallback" }
                        }
                    },
                    Api.find.server { id ->
                        if (id == 1) custom { raise(NotFound("one")) }
                        else deliver { raise(NotFound("two")) }
                    },
                ]
            }.test {
                assertEquals("fallback", either { lookup() }.getOrNull())
                assertEquals(NotFound("one"), either { Api.find(1) }.leftOrNull())
                assertEquals(NotFound("two"), either { Api.find(2) }.leftOrNull())
            }
            val finished = spans.finishedSpanItems
            assertTrue(finished.single { it.name == "plain" }.attributes.isEmpty)
            assertEquals("404", finished.single { it.name == "explicit" }.attributes[statusKey])
            val http = finished.single { it.kind == SpanKind.SERVER && it.name == "GET /lookup" }
            assertEquals(200L, http.attributes[OtelKey.longKey("http.response.status_code")])
            val overridden = finished.single { it.name == "custom" }
            assertEquals("custom", overridden.attributes[OtelKey.stringKey("invitation.reason")])
            assertEquals(1, overridden.attributes.size())
            val failed = finished.single { it.name == "deliver" }
            assertEquals(StatusCode.ERROR, failed.status.statusCode)
            assertNull(failed.attributes[reasonKey])
            assertEquals(StatusCode.UNSET, finished.single { it.spanId == failed.parentSpanId }.status.statusCode)
        }
}
