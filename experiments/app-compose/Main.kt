package invitations

import arrow.core.raise.ensure
import arrow.core.raise.withError
import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resource.context.autoCloseable
import arrow.fx.coroutines.resource.context.install
import com.zaxxer.hikari.HikariDataSource
import com.zaxxer.hikari.HikariConfig
import http.*
import http.Method.GET
import http.app.*
import http.config.port
import http.micrometer.telemetry
import invitations.ApiError.*
import io.github.nomisrev.config.*
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private data class Database(val url: String, val user: String, val password: Secret)
private val database = config(string("URL").required(), string("USER").required(), secret("PASSWORD").required(), ::Database)

val storage = component(database.prefixed("DATABASE")) { db, meters: MeterRegistry ->
    val pool = autoCloseable {
        HikariDataSource(HikariConfig().apply {
            jdbcUrl = db.url
            username = db.user
            password = db.password.reveal()
            metricRegistry = meters
        })
    }
    ready("database") { pool.query { it.isValid(1) } }
    Store(pool).apply { migrate() }
}

private data class Tokens(val issuer: String, val audience: String)
private val tokens = config(string("ISSUER").required(), string("AUDIENCE").required(), ::Tokens).prefixed("TOKENS")

private data class Retention(val lifetime: Duration, val purge: Duration)
private val retention = config(
    duration("INVITATION_LIFETIME").validate("positive") { it.isPositive() }.default(7.days),
    duration("PURGE_EVERY").validate("positive") { it.isPositive() }.default(1.hours),
    ::Retention,
)

val invitationApi = feature(tokens, retention) { jwt, policy, store: Store ->
    val verifier = Jwt.verifier<Access>(jwt.issuer, jwt.audience, type = "at+jwt")
    val users = Authentication(bearer) { token -> withError({ _: JwtProblem -> Unauthorized }) { verifier.verify(token) } }

    every(policy.purge) { span("purge invitations") { store.purge(before = now()) } }

    [
        Api.invite.server(users) { user, invite ->
            ensure('@' in invite.email) { Invalid(["not an address: ${invite.email}"]) }
            store.create(invite.email, by = user.sub, expires = now() + policy.lifetime)
        },
        Api.find.server { id -> store.find(id) ?: raise(NotFound("invitation $id")) },
    ]
}

val expiring = Endpoint(GET, Api.invitation / "expiring", ok(json<Boolean>()), apiError)
val warning = duration("WARN_BEFORE").validate("positive") { it.isPositive() }.default(1.hours)

val reminders = feature(warning) { warning, store: Store ->
    [
        expiring.server { id ->
            val invitation = store.find(id) ?: raise(NotFound("invitation $id"))
            val remaining = invitation.expires - now()
            remaining.isPositive() && remaining <= warning
        },
    ]
}

context(_: ResourceScope)
suspend fun prometheus() =
    install({ PrometheusMeterRegistry(PrometheusConfig.DEFAULT) }) { registry, _ -> registry.close() }

val metrics = Endpoint(GET, "metrics", ok(text()))
val adminPort = port("ADMIN_PORT").default(Port(9090))

val api = storage then (invitationApi + reminders)

val app = application(adminPort, api) { admin, api ->
    val meters = prometheus()
    serve(routes(health + metrics.server { meters.scrape() }), admin)

    observed(meters.telemetry()) { routes(api(meters)) }
}

fun main(args: Array<String>) = app.run(netty(), args)
