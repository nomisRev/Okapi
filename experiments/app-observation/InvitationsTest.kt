package observation

import arrow.core.raise.either
import http.*
import http.Method.GET
import invitations.Access
import invitations.Api
import invitations.ApiError
import invitations.Invite
import invitations.Settings
import invitations.app
import invitations.bearer
import io.github.nomisrev.jwt.*
import io.opentelemetry.api.common.AttributeKey as OtelKey
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.instrumentation.jdbc.datasource.JdbcTelemetry
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.*
import kotlin.time.Duration.Companion.hours
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test

class InvitationsTest {
    @Test
    suspend fun `the application chooses the database and the host supplies time and transport`() {
        val settings = Settings("jdbc:h2:mem:observed", "https://id.example.com", 1.hours)
        val clock = object : Clock { override fun now() = Instant.parse("2026-12-24T12:00:00Z") }
        val key = SigningKey.generate(Algorithm.ES256, kid = "test")
        val keys = Endpoint(GET, ".well-known/jwks.json", ok(json<JsonObject>()))
        val issuer = routes(keys.server { jwkSet(key) })
        val claims = Access(settings.issuer, "invitations", "ada", (clock.now() + 2.hours).epochSeconds)
        val token = Jwt.sign(claims, key, type = "at+jwt")
        val spans = InMemorySpanExporter.create()
        val sdk = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .build()

        sdk.use {
            app(settings, sdk, JdbcTelemetry.create(sdk)).test(clock = clock, upstream = issuer) {
                val api = contextOf<HttpClient>().with(bearer) { token }
                context(api) {
                    val made = either { Api.invite(Invite("grace@example.com")) }.getOrNull()!!
                    assertEquals("ada", made.invitedBy)
                    assertEquals(clock.now() + settings.lifetime, made.expires)
                    assertEquals(made, either { Api.find(made.id) }.getOrNull())
                    assertEquals(ApiError.NotFound("invitation 42"), either { Api.find(42) }.leftOrNull())
                }
            }

            val finished = spans.finishedSpanItems
            val request = finished.single { it.kind == SpanKind.SERVER && it.name == "POST /invitations" }
            val create = finished.single { it.name == "create invitation" }
            assertEquals(request.spanId, create.parentSpanId)
            assertEquals(3600L, create.attributes[OtelKey.longKey("invitation.lifetime.seconds")])
            val rejection = OtelKey.stringKey("api.error.status")
            val missing = finished.single { it.attributes[rejection] == "404" }
            assertEquals("find invitation", missing.name)
            assertEquals("not_found", missing.attributes[OtelKey.stringKey("api.error.reason")])
            assertEquals(2, missing.attributes.size())
            assertEquals(StatusCode.UNSET, missing.status.statusCode)
            val server = finished.single { it.spanId == missing.parentSpanId }
            assertEquals(SpanKind.SERVER, server.kind)
            assertEquals(StatusCode.UNSET, server.status.statusCode)
            val find = finished.single { it.name == "find invitation" && it.attributes[rejection] == null }
            val id = OtelKey.longKey("invitation.id")
            val expires = OtelKey.longKey("invitation.expires")
            assertEquals(1L, create.attributes[id])
            assertEquals((clock.now() + settings.lifetime).epochSeconds, create.attributes[expires])
            assertEquals(create.attributes[id], find.attributes[id])
            assertEquals(create.attributes[expires], find.attributes[expires])
            assertEquals(3, create.attributes.size())
            assertEquals(2, find.attributes.size())
            assertTrue(finished.any { it.kind == SpanKind.CLIENT && it.parentSpanId == request.spanId })
            assertTrue(finished.any { it.kind == SpanKind.CLIENT && it.parentSpanId == create.spanId })
        }
    }
}
