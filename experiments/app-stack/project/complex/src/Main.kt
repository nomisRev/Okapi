package complex

import arrow.fx.coroutines.ResourceScope
import arrow.fx.coroutines.resource.context.autoCloseable
import arrow.fx.coroutines.resource.context.install
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import http.Endpoint
import http.HttpClient
import http.MediaType
import http.Method.GET
import http.Method.POST
import http.Path
import http.Port
import http.Route
import http.Security
import http.Telemetry
import http.app.ApplicationScope
import http.app.at
import http.app.netty
import http.app.now
import http.app.observed
import http.app.serverApp
import http.config.port
import http.div
import http.invoke
import http.json
import http.micrometer.telemetry
import http.app.serve
import http.ok
import http.routes
import http.server
import http.secured
import http.span
import http.text
import io.github.nomisrev.config.Config
import io.github.nomisrev.config.Secret
import io.github.nomisrev.config.config
import io.github.nomisrev.config.duration
import io.github.nomisrev.config.int
import io.github.nomisrev.config.secret
import io.github.nomisrev.config.string
import io.micrometer.prometheusmetrics.PrometheusConfig
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry
import java.util.concurrent.ConcurrentHashMap
import javax.sql.DataSource
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import arrow.core.raise.recover
import http.client
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

// ───── Settings: one per feature, combined by hand. `config` takes at most four, so five need a nesting of their own.

data class Database(val url: String, val user: String, val password: Secret, val connections: Int)
val database = config(string("URL").required(), string("USER").required(), secret("PASSWORD").required(), int("CONNECTIONS").default(10), ::Database).prefixed("DATABASE")

data class DirectorySettings(val url: String, val tokenUrl: String, val clientId: String, val secret: Secret)
val directorySettings = config(string("URL").required(), string("TOKEN_URL").required(), string("CLIENT_ID").required(), secret("CLIENT_SECRET").required(), ::DirectorySettings).prefixed("DIRECTORY")

data class InvitationSettings(val lifetime: Duration, val purge: Duration)
val invitationSettings = config(duration("LIFETIME").default(60.minutes), duration("PURGE_EVERY").default(1.minutes), ::InvitationSettings).prefixed("INVITATIONS")

data class NotificationSettings(val broker: String, val cacheTtl: Duration)
val notificationSettings = config(string("BROKER_URL").required(), duration("CACHE_TTL").default(5.minutes), ::NotificationSettings).prefixed("NOTIFICATIONS")

data class Features(val invitations: InvitationSettings, val notifications: NotificationSettings)
data class Settings(val database: Database, val directory: DirectorySettings, val features: Features, val admin: Port)
val settings: Config<Settings> = config(
    database, directorySettings,
    config(invitationSettings, notificationSettings, ::Features),
    port("ADMIN_PORT").default(Port(9090)),
    ::Settings,
)

// ───── Dependencies: resources as functions.

context(_: ResourceScope)
suspend fun hikari(database: Database): HikariDataSource = autoCloseable {
    HikariDataSource(HikariConfig().apply { jdbcUrl = database.url; username = database.user; password = database.password.reveal(); maximumPoolSize = database.connections })
}

interface Cache { suspend fun get(key: String): String?; suspend fun put(key: String, value: String, ttl: Duration) }
interface Broker { suspend fun publish(topic: String, message: String); fun subscribe(topic: String): Flow<String> }

context(_: ResourceScope)
suspend fun memoryCache(): Cache = install({ object : Cache {
    val map = ConcurrentHashMap<String, String>()
    override suspend fun get(key: String) = map[key]
    override suspend fun put(key: String, value: String, ttl: Duration) { map[key] = value }
} }) { _, _ -> }

context(_: ResourceScope)
suspend fun broker(url: String): Broker = install({ object : Broker {
    val channel = Channel<String>(Channel.UNLIMITED)
    override suspend fun publish(topic: String, message: String) { channel.send(message) }
    override fun subscribe(topic: String): Flow<String> = channel.receiveAsFlow()
} }) { broker, _ -> }

context(_: ResourceScope)
suspend fun prometheus(): PrometheusMeterRegistry = install({ PrometheusMeterRegistry(PrometheusConfig.DEFAULT) }) { r, _ -> r.close() }

// ───── An outgoing typed service with OAuth client credentials. The library has no OAuth client: written by hand.

@Serializable data class Person(val id: String, val name: String)
@Serializable data class TokenRequest(val grant_type: String, val client_id: String, val client_secret: String)
@Serializable data class TokenResponse(val access_token: String, val expires_in: Long)

object DirectoryApi {
    val bearer = Security.bearer()
    val person = Endpoint(GET, "users" / Path.string("id"), ok(json<Person>())).secured(bearer)
    val token = Endpoint(POST, "oauth/token", ok(json<TokenResponse>())) { json<TokenRequest>() }
}

/**
 * The directory of another team, called with a token of ours. What a feature is given is the call, a function, and no
 * client: a second service is a second function, and the client in the context stays the one that reaches everything.
 */
context(http: HttpClient, clock: Clock)
fun directory(s: DirectorySettings): suspend (String) -> Person {
    val issue = DirectoryApi.token.client(http.at(s.tokenUrl))
    val lock = Mutex()
    var cached: Pair<String, Instant>? = null
    suspend fun token(): String = lock.withLock {
        cached?.takeIf { it.second > clock.now() }?.first
            ?: issue(TokenRequest("client_credentials", s.clientId, s.secret.reveal())).let { answer ->
                answer.access_token.also { cached = it to clock.now() + (answer.expires_in - 30).seconds }
            }
    }
    val person = DirectoryApi.person.client(http.at(s.url)) { token() }
    // A secured endpoint without errors is still a function in `Raise<Nothing>`: the overload that a plain endpoint has is missing.
    return { id -> recover({ person(id) }) { it } }
}

// ───── Features: settings, routes, jobs, readiness.

@Serializable data class Invited(val id: Int, val email: String, val by: String)
object InvitationsApi { val find = Endpoint(GET, "invitations" / Path.int("id"), ok(json<Invited>())) }

context(_: HttpClient, _: Clock, _: Telemetry)
suspend fun ApplicationScope.invitations(s: InvitationSettings, pool: DataSource, person: suspend (String) -> Person, broker: Broker): List<Route> {
    ready("database") { withContext(Dispatchers.IO) { pool.connection.use { it.isValid(1) } } }
    launch { while (true) { kotlinx.coroutines.delay(s.purge); span("purge") { now() } } }
    return [InvitationsApi.find.server { id: Int -> val p = person("u$id"); broker.publish("invited", p.id); Invited(id, "x@example.com", p.name) }]
}

object NotificationsApi { val last = Endpoint(GET, "notifications/last", ok(text())) }

context(_: Telemetry)
suspend fun ApplicationScope.notifications(s: NotificationSettings, broker: Broker, cache: Cache): List<Route> {
    ready("broker") { true }
    launch { broker.subscribe("invited").collect { m -> span("notify") { cache.put("last", m, s.cacheTtl) } } }
    return [NotificationsApi.last.server { cache.get("last") ?: "none" }]
}

// ───── The application without its technology: what `main` serves and what a test calls.
context(_: HttpClient, _: Clock, _: Telemetry)
suspend fun ApplicationScope.features(config: Settings, pool: DataSource, cache: Cache, broker: Broker): List<Route> {
    return invitations(config.features.invitations, pool, directory(config.directory), broker) +
        notifications(config.features.notifications, broker, cache)
}

private val metrics = Endpoint(GET, "metrics", ok(text(MediaType.Text.Plain)))

fun main(args: Array<String>) = serverApp(netty(), settings, args) { config ->
    val meters = prometheus()
    // On a port of its own, and outside of `observed`: nobody wants a trace of a probe.
    serve(routes(health + metrics.server { meters.scrape() }), config.admin)
    observed(meters.telemetry()) {
        routes(features(config, hikari(config.database), memoryCache(), broker(config.features.notifications.broker)))
    }
}
