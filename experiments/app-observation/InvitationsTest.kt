package observation

import arrow.core.raise.either
import arrow.core.raise.ensure
import arrow.core.raise.withError
import arrow.fx.coroutines.resource.context.autoCloseable
import com.zaxxer.hikari.HikariDataSource
import http.*
import http.Method.GET
import http.app.verifier
import invitations.Access
import invitations.Api
import invitations.ApiError
import invitations.ApiError.*
import invitations.Invite
import invitations.Store
import invitations.bearer
import io.github.nomisrev.jwt.*
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.SpanKind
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

private typealias Users = Authentication<String, Access, ApiError>
private data class Settings(val jdbcUrl: String, val issuer: String, val lifetime: Duration)
private val lifetimeSeconds = AttributeKey.long("invitation.lifetime.seconds")

context(clock: Clock, _: Tracer, meter: Meter)
private fun invitations(db: Store, users: Users, lifetime: Duration): Routes {
    val created = meter.counter("invitations.created")
    return [
        Api.invite.server(users) { user, invite ->
            ensure('@' in invite.email) { Invalid(["not an address"]) }
            span("create invitation") { work ->
                work[lifetimeSeconds] = lifetime.inWholeSeconds
                db.create(invite.email, by = user.sub, expires = clock.now() + lifetime)
                    .also { created.increment() }
            }
        },
        Api.find.server { id -> db.find(id) ?: raise(NotFound("invitation $id")) },
    ]
}

private fun app(settings: Settings, otel: OpenTelemetry) = application {
    observed(otel) {
        val pool = autoCloseable { HikariDataSource().apply { jdbcUrl = settings.jdbcUrl } }
        val db = Store(JdbcTelemetry.create(otel).wrap(pool)).apply { migrate() }
        val verifier = Jwt.verifier<Access>(settings.issuer, "invitations", type = "at+jwt")
        val users: Users = Authentication(bearer) { token ->
            withError({ _: JwtProblem -> Unauthorized }) { verifier.verify(token) }
        }
        invitations(db, users, settings.lifetime)
    }
}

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
            app(settings, sdk).test(clock = clock, upstream = issuer) {
                val api = contextOf<HttpClient>().with(bearer) { token }
                context(api) {
                    val made = either { Api.invite(Invite("grace@example.com")) }.getOrNull()!!
                    assertEquals("ada", made.invitedBy)
                    assertEquals(clock.now() + settings.lifetime, made.expires)
                    assertEquals(made, either { Api.find(made.id) }.getOrNull())
                }
            }

            val finished = spans.finishedSpanItems
            val request = finished.single { it.kind == SpanKind.SERVER && it.name == "POST /invitations" }
            val create = finished.single { it.name == "create invitation" }
            assertEquals(request.spanId, create.parentSpanId)
            assertTrue(finished.any { it.kind == SpanKind.CLIENT && it.parentSpanId == request.spanId })
            assertTrue(finished.any { it.kind == SpanKind.CLIENT && it.parentSpanId == create.spanId })
        }
    }
}
