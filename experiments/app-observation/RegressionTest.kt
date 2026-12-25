package observation

import arrow.core.raise.either
import arrow.fx.coroutines.resourceScope
import arrow.fx.coroutines.resource.context.install
import http.*
import http.Method.GET
import invitations.*
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlin.test.*
import kotlin.time.*
import kotlin.time.Duration.Companion.hours
import io.github.nomisrev.jwt.*
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Test

class RegressionTest {
    @Test
    suspend fun `failed counter registration cannot undo the response to a committed invitation`() {
        val settings = Settings("jdbc:h2:mem:guard", "https://id.example.com", 1.hours)
        val clock = object : Clock { override fun now() = Instant.parse("2026-12-24T12:00:00Z") }
        val key = SigningKey.generate(Algorithm.ES256, kid = "test")
        val keys = Endpoint(GET, ".well-known/jwks.json", ok(json<JsonObject>()))
        val issuer = routes(keys.server { jwkSet(key) })
        val claims = Access(settings.issuer, "invitations", "ada", (clock.now() + 2.hours).epochSeconds)
        val token = Jwt.sign(claims, key, type = "at+jwt")
        val registry = SimpleMeterRegistry()
        try {
            registry.config().onMeterAdded { if (it.id.name == "invitations.created") error("counter failed") }
            application(metrics = registry.metrics(), setup = invitations(settings)).test(clock = clock, upstream = issuer) {
                val api = contextOf<HttpClient>().with(bearer) { token }
                context(api) {
                    val result = runCatching { either { Api.invite(Invite("grace@example.com")) } }
                    assertEquals("grace@example.com", either { Api.find(1) }.getOrNull()?.email)
                    assertEquals(1, result.getOrThrow().getOrNull()?.id)
                }
            }
        } finally {
            registry.close()
        }
    }

    @Test
    suspend fun `a timer failure preserves the response and runs the handler once`() {
        val endpoint = Endpoint(GET, "write", ok(text()))
        val registry = SimpleMeterRegistry()
        try {
            registry.config().onMeterAdded { if (it.id.name == "http.server.requests") error("timer failed") }
            var writes = 0
            val trace = application(metrics = registry.metrics()) {
                [endpoint.server {
                    writes++
                    "complete"
                }]
            }.record { assertEquals("complete", endpoint()) }
            assertEquals(1, writes)
            assertEquals(Status.Ok, trace.server(endpoint).single().status)
        } finally {
            registry.close()
        }
    }

    @Test
    suspend fun `request resources close on each call and application resources close at shutdown`() {
        val endpoint = Endpoint(GET, "work", ok(text()))
        var opened = 0
        var closed = 0
        var released = false
        application {
            install({ Unit }) { _, _ -> released = true }
            [endpoint.server {
                resourceScope {
                    install({ opened++ }) { _, _ -> closed++ }
                    "complete"
                }
            }]
        }.test {
            repeat(10) { endpoint() }
            assertEquals(10, opened)
            assertEquals(10, closed)
            assertFalse(released)
        }
        assertTrue(released)
    }

    @Test
    suspend fun `only diagnostics shorten a reason`() {
        val reason = "a".repeat(90)
        val endpoint = Endpoint(GET, "work", ok(text()), case(Status.NotFound, text(), reason = reason))
        val app = application { [endpoint.server { raise("private") }] }
        val trace = app.record { assertEquals("private", either { endpoint() }.leftOrNull()) }
        assertEquals(reason, trace.server(endpoint).single().reason)
        val failure = assertFailsWith<AssertionError> {
            app.test {
                either { endpoint() }
                fail("show trace")
            }
        }
        assertTrue(failure.suppressedExceptions.single().message!!.endsWith(reason.take(80)))
    }
}
