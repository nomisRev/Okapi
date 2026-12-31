package invitations

import arrow.core.raise.ensure
import arrow.core.raise.withError
import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resource.context.autoCloseable
import arrow.fx.coroutines.resource.context.install
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import http.Authentication
import http.Endpoint
import http.HttpClient
import http.MediaType
import http.Method.GET
import http.Route
import http.Telemetry
import http.app.ApplicationScope
import http.app.netty
import http.app.now
import http.app.observed
import http.app.serverApp
import http.app.verifier
import http.micrometer.telemetry
import http.ok
import http.otel.telemetry
import http.plus
import http.routes
import http.server
import http.span
import http.text
import invitations.ApiError.Invalid
import invitations.ApiError.NotFound
import invitations.ApiError.Unauthorized
import io.github.nomisrev.config.Secret
import io.github.nomisrev.config.config
import io.github.nomisrev.config.duration
import io.github.nomisrev.config.int
import io.github.nomisrev.config.secret
import io.github.nomisrev.config.string
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.micrometer.core.instrument.MeterRegistry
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
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import io.opentelemetry.api.GlobalOpenTelemetry
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.instrumentation.jdbc.datasource.JdbcTelemetry
import io.opentelemetry.sdk.autoconfigure.AutoConfiguredOpenTelemetrySdk
import javax.sql.DataSource
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ───────────────────────── The settings, described once ─────────────────────────

data class Database(val url: String, val user: String, val password: Secret, val connections: Int)

data class Tokens(val issuer: String, val audience: String)

data class Settings(val database: Database, val tokens: Tokens, val lifetime: Duration, val purge: Duration)

val settings = config(
    config(
        string("URL").described("JDBC URL").required(),
        string("USER").required(),
        secret("PASSWORD").required(),
        int("CONNECTIONS").validate("at least 1") { it > 0 }.default(10),
        ::Database,
    ).prefixed("DATABASE"),
    config(string("ISSUER").required(), string("AUDIENCE").required(), ::Tokens).prefixed("TOKENS"),
    duration("INVITATION_LIFETIME").default(7.days),
    duration("PURGE_EVERY").default(1.hours),
    ::Settings,
)

// ───────────────────────── Resources: functions with `ResourceScope` in their context ─────────────────────────

/** The pool. [configure] is Hikari's own configuration: what it reports to is said there, as Hikari has it. */
context(_: ResourceScope)
suspend fun hikari(database: Database, configure: HikariConfig.() -> Unit = {}): HikariDataSource = autoCloseable {
    HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = database.url
            username = database.user
            password = database.password.reveal()
            maximumPoolSize = database.connections
            configure()
        },
    )
}

/**
 * The SDK of OpenTelemetry as the `OTEL_*` variables say. Closing it sends what it still holds.
 * A program that is started with OpenTelemetry's Java agent has the agent's instead, and makes none (`OTEL_JAVAAGENT` is for this prototype).
 */
context(_: ResourceScope)
suspend fun openTelemetry(): OpenTelemetry =
    if (System.getenv("OTEL_JAVAAGENT") != null) GlobalOpenTelemetry.get()
    else autoCloseable { AutoConfiguredOpenTelemetrySdk.builder().disableShutdownHook().build().openTelemetrySdk }

/** A registry that Prometheus reads. */
context(_: ResourceScope)
suspend fun prometheus(): PrometheusMeterRegistry = install({ PrometheusMeterRegistry(PrometheusConfig.DEFAULT) }) { registry, _ -> registry.close() }

private val metrics = Endpoint(GET, "metrics", ok(text(MediaType.Text.Plain)))

fun PrometheusMeterRegistry.route(): Route = metrics.server { scrape() }

// ───────────────────────── The application ─────────────────────────

/**
 * What the application is made of, in the order that it is made. It names no OpenTelemetry and no Micrometer:
 * it is given a pool, and it tells the telemetry in its context of its own work.
 */
context(_: HttpClient, _: Clock, _: Telemetry)
suspend fun ApplicationScope.invitations(config: Settings, pool: DataSource): List<Route> {
    val store = Store(pool).apply { migrate() }
    ready("database") { pool.query { it.isValid(1) } }

    // A job of the application. It is cancelled when the server has stopped, and the pool is closed when it has ended.
    launch {
        while (true) {
            delay(config.purge)
            span("purge invitations") { store.purge(before = now()) }
        }
    }

    // The keys of the issuer are read with the client of the application, and a token expires by its clock.
    val tokens = Jwt.verifier<Access>(config.tokens.issuer, config.tokens.audience, type = "at+jwt")
    val users = Authentication(bearer) { token -> withError({ _: JwtProblem -> Unauthorized }) { tokens.verify(token) } }

    return [
        Api.invite.server(users) { user, invite ->
            ensure('@' in invite.email) { Invalid(["not an address: ${invite.email}"]) }
            store.create(invite.email, by = user.sub, expires = now() + config.lifetime)
        },
        Api.find.server { id -> store.find(id) ?: raise(NotFound("invitation $id")) },
    ]
}

/** The other way: one observation of Micrometer for an exchange, and handlers that make a timer and a span of it. Spring Boot writes these lines for its users. */
fun observations(otel: OpenTelemetry, meters: MeterRegistry): ObservationRegistry {
    val tracer = OtelTracer(otel.getTracer("micrometer"), OtelCurrentTraceContext()) { }
    val propagator = OtelPropagator(otel.propagators, otel.getTracer("micrometer"))
    return ObservationRegistry.create().apply {
        observationConfig()
            .observationHandler(DefaultMeterObservationHandler(meters))
            .observationHandler(
                ObservationHandler.FirstMatchingCompositeObservationHandler(
                    PropagatingReceiverTracingObservationHandler<ReceiverContext<*>>(tracer, propagator),
                    PropagatingSenderTracingObservationHandler<SenderContext<*>>(tracer, propagator),
                    DefaultTracingObservationHandler(tracer),
                )
            )
    }
}

/** Where the technologies are named, and nowhere else. Without the lines that name them, the application is the same and tells nobody. */
fun main(args: Array<String>) = serverApp(netty(), settings, args) { config ->
    val otel: OpenTelemetry = openTelemetry()            // made first, so closed last: what the shutdown did is still sent
    val meters: PrometheusMeterRegistry = prometheus()
    val telemetry = if (System.getenv("TELEMETRY") == "observation") observations(otel, meters).telemetry() else otel.telemetry() + meters.telemetry()

    // Hikari reports to Micrometer by itself, and OpenTelemetry has its own DataSource for the statements of JDBC.
    val hikari = hikari(config.database) { metricRegistry = meters }
    // Under the agent JDBC is the agent's to trace: its own DataSource next to the agent's is a NoSuchMethodError (measured).
    val pool = if (System.getenv("OTEL_JAVAAGENT") != null) hikari else JdbcTelemetry.create(otel).wrap(hikari)

    observed(telemetry) {
        routes(invitations(config, pool) + health + meters.route())
    }
}
