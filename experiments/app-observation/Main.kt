package invitations

import arrow.core.raise.ensure
import arrow.core.raise.withError
import arrow.fx.coroutines.resource.context.autoCloseable
import com.zaxxer.hikari.HikariDataSource
import http.*
import http.app.netty
import http.app.verifier
import invitations.ApiError.*
import io.github.nomisrev.config.*
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.instrumentation.jdbc.datasource.JdbcTelemetry
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import observation.*

private typealias Users = Authentication<String, Access, ApiError>
data class Settings(val jdbcUrl: String, val issuer: String, val lifetime: Duration)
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

fun app(settings: Settings, otel: OpenTelemetry = OpenTelemetry.noop()) = application(otel.instruments("invitations")) {
    val pool = autoCloseable { HikariDataSource().apply { jdbcUrl = settings.jdbcUrl } }
    val db = Store(JdbcTelemetry.create(otel).wrap(pool)).apply { migrate() }
    val verifier = Jwt.verifier<Access>(settings.issuer, "invitations", type = "at+jwt")
    val users: Users = Authentication(bearer) { token ->
        withError({ _: JwtProblem -> Unauthorized }) { verifier.verify(token) }
    }
    invitations(db, users, settings.lifetime)
}

private val settings = config(
    string("DATABASE_URL").required(),
    string("ISSUER").required(),
    duration("INVITATION_LIFETIME").validate("positive") { it.isPositive() }.default(7.days),
    ::Settings,
)

fun main(args: Array<String>) = runApplication(netty(), settings, args, ::app)
