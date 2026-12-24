package invitations

import arrow.core.raise.either
import http.*
import http.Method.GET
import http.app.*
import io.github.nomisrev.config.*
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.SigningKey
import io.github.nomisrev.jwt.jwkSet
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject

private const val issuer = "https://id.example.com"
private val settings = source("test", mapOf(
    "DATABASE_URL" to "jdbc:h2:mem:invites",
    "DATABASE_USER" to "sa",
    "DATABASE_PASSWORD" to "test",
    "TOKENS_ISSUER" to issuer,
    "TOKENS_AUDIENCE" to "invitations",
    "INVITATION_LIFETIME" to "1h",
    "PURGE_EVERY" to "1m",
    "WARN_BEFORE" to "10m",
    "ADMIN_PORT" to "9150",
))

class AppTest {
    @Test
    fun `one endpoint only needs its handler`() = runTest {
        val hello = Endpoint(GET, "hello", ok(text()))
        val greeting = application { routes(hello.server { "Hello" }) }
        greeting.test { assertEquals("Hello", hello()) }
    }

    @Test
    fun `two features can ask for different dependencies`() = runTest {
        val welcome = Endpoint(GET, "welcome", ok(text()))
        val today = Endpoint(GET, "today", ok(text()))
        val greeting = feature(string("GREETING").default("Hello")) { greeting, name: String ->
            [welcome.server { "$greeting $name" }]
        }
        val date = feature(string("LABEL").default("Today")) { label, clock: Clock ->
            [today.server { "$label ${clock.now()}" }]
        }
        val site = application(greeting, date) { greeting, date ->
            routes(greeting("Ada") + date(contextOf<Clock>()))
        }
        val fixed = object : Clock { override fun now() = Instant.parse("2026-12-24T12:00:00Z") }
        site.test(clock = fixed) {
            assertEquals("Hello Ada", welcome())
            assertEquals("Today ${fixed.now()}", today())
        }
    }

    @Test
    fun `one application serves the API and its own separate probes and meters`() = runBlocking {
        val key = SigningKey.generate(Algorithm.ES256, kid = "test")
        val keys = Endpoint(GET, ".well-known/jwks.json", ok(json<JsonObject>()))
        val upstream = routes(keys.server { jwkSet(key) })
        val clock = object : Clock {
            var time = Instant.parse("2026-12-24T12:00:00Z")
            override fun now() = time
        }
        val token = Jwt.sign(Access(issuer, "invitations", "ada", (clock.now() + 2.hours).epochSeconds), key, type = "at+jwt")
        app.test(settings, upstream, clock) {
            val api = contextOf<HttpClient>()
            val admin = at(Port(9150))
            val ready = Request(GET, ["health", "ready"])
            assertEquals(Status.NotFound, api(ready).status)
            assertEquals("""{"serving":true,"database":true}""", admin(ready).body.decodeToString())

            context(api.with(bearer) { token }) {
                val input = Invite("grace@example.com")
                val made = either { Api.invite(input) }.getOrNull()!!
                assertEquals(Invitation(made.id, input.email, "ada", clock.now() + 1.hours), made)
                assertEquals(made, either { Api.find(made.id) }.getOrNull())
                assertEquals(false, either { expiring(made.id) }.getOrNull())
                clock.time += 55.minutes
                assertEquals(true, either { expiring(made.id) }.getOrNull())
                clock.time += 3.hours
                assertEquals(ApiError.Unauthorized, either { Api.invite(input) }.leftOrNull())
            }
            val scrape = context(admin) { metrics() }
            assertContains(scrape, """uri="/invitations/{id}"""")
            assertContains(scrape, "http_client_requests")
            assertContains(scrape, "hikaricp_connections")
            assertFalse(scrape.contains("/health"))
        }
    }

    @Test
    fun `all bad settings are reported before a component starts`() = runTest {
        var started = false
        val resource = component(string("FIRST").required()) { _, _: Unit -> started = true }
        val service = component(string("SECOND").required()) { _, _: Unit -> routes(metrics.server { "ok" }) }
        val probe = application(adminPort, resource then service) { _, api -> api(Unit) }
        val bad = source("bad", mapOf("PORT" to "bad", "ADMIN_PORT" to "bad"))
        assertEquals(4, probe.settings.fields.size)
        val exception = assertFailsWith<ConfigException> { probe.test(bad) { fail() } }
        for (key in ["PORT in bad", "ADMIN_PORT in bad", "FIRST missing", "SECOND missing"]) {
            assertContains(exception.message.orEmpty(), key)
        }
        assertFalse(started)
    }

    @Test
    fun `a job finishes before the resource it uses is closed`() = runTest {
        val log = mutableListOf<String>()
        val resource = component(adminPort) { _, _: Unit ->
            install({ "open".also { log += it } }) { _, _ -> log += "close" }
        }
        val service = component(adminPort) { _, dependency: String ->
            launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { log += "job ended with $dependency" }
            }
            routes(metrics.server { dependency })
        }
        val probe = application(adminPort, resource then service) { _, api -> api(Unit) }
        probe.test(settings) { assertEquals("open", metrics()) }
        assertEquals(["open", "job ended with open", "close"], log)
    }
}
