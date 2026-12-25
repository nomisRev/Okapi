package invitations

import arrow.core.raise.ensure
import arrow.core.raise.withError
import arrow.fx.coroutines.resource.context.autoCloseable
import com.zaxxer.hikari.HikariDataSource
import http.*
import http.app.netty
import http.app.verifier
import http.netty.ContextCapture
import invitations.ApiError.*
import io.github.nomisrev.config.*
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.context.Context
import io.opentelemetry.extension.kotlin.asContextElement
import io.opentelemetry.instrumentation.jdbc.datasource.JdbcTelemetry
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import observation.*

private typealias Users = Authentication<String, Access, ApiError>
data class Settings(val jdbcUrl: String, val issuer: String, val lifetime: Duration)

private val invitation = Attributes<Invitation>(
    AttributeKey.long("invitation.id").from { it.id.toLong() },
    AttributeKey.long("invitation.expires").from { it.expires.epochSeconds },
)
private val lifetimeSeconds = AttributeKey.long("invitation.lifetime.seconds").from(Duration::inWholeSeconds)
private val reason = AttributeKey.string("invitation.rejection").from<ApiError> {
    when (it) {
        is Invalid -> "invalid"
        is NotFound -> "not_found"
        Unauthorized -> "unauthorized"
    }
}
private val rejection = SpanError(reason)
private val createInvitation = Span(
    "create invitation", attributes = lifetimeSeconds, error = rejection, result = invitation,
)
private val findInvitation = Span("find invitation", error = rejection, result = invitation)
private val created = Counter("invitations.created")

context(clock: Clock, _: Tracer, _: Meter)
private fun invitations(db: Store, users: Users, lifetime: Duration): Routes {
    return [
        Api.invite.server(users) { user, invite ->
            createInvitation(lifetime) {
                ensure('@' in invite.email) { Invalid(["not an address"]) }
                db.create(invite.email, by = user.sub, expires = clock.now() + lifetime)
                    .also { created.increment() }
            }
        },
        Api.find.server { id ->
            findInvitation { db.find(id) ?: raise(NotFound("invitation $id")) }
        },
    ]
}

fun app(
    settings: Settings,
    otel: OpenTelemetry = GlobalOpenTelemetry.getOrNoop(),
    jdbc: JdbcTelemetry? = null,
) = application(otel.instruments("invitations")) {
    val pool = autoCloseable { HikariDataSource().apply { jdbcUrl = settings.jdbcUrl } }
    val db = Store(jdbc?.wrap(pool) ?: pool).apply { migrate() }
    val verifier = Jwt.verifier<Access>(settings.issuer, "invitations", type = "at+jwt")
    val users: Users = Authentication(bearer) { token ->
        withError({ _: JwtProblem -> Unauthorized }) { verifier.verify(token) }
    }
    val database = Readiness("database") { pool.query { it.isValid(1) } }
    invitations(db, users, settings.lifetime) + health(database)
}

private val settings = config(
    string("DATABASE_URL").required(),
    string("ISSUER").required(),
    duration("INVITATION_LIFETIME").validate("positive") { it.isPositive() }.default(7.days),
    ::Settings,
)

fun main(args: Array<String>) {
    val capture = ContextCapture { Context.current().asContextElement() }
    runApplication(netty(capture = capture), settings, args, ::app)
}
