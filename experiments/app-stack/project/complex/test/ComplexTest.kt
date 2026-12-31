package complex

import http.Endpoint
import http.HttpClient
import http.Method.GET
import http.Method.POST
import http.Port
import http.Request
import http.Telemetry
import http.app.testApp
import http.invoke
import http.json
import http.ok
import http.routes
import http.server
import io.github.nomisrev.config.Secret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import http.decodeToString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

class Fixed(var at: Instant) : Clock { override fun now() = at }

class ComplexTest {
    @Test
    fun `the app with a fake directory and clock and an h2 pool`() = runTest {
        val config = Settings(
            Database("jdbc:h2:mem:c;DB_CLOSE_DELAY=-1", "sa", Secret("s"), 2),
            DirectorySettings("https://directory.example.com", "https://id.example.com", "me", Secret("s")),
            Features(InvitationSettings(60.minutes, 1.minutes), NotificationSettings("mem://", 5.minutes)),
            Port(9091),
        )
        // One handler answers every upstream, the issuer of tokens and the directory both: routes do not look at the origin.
        val upstream = routes(
            DirectoryApi.token.server { TokenResponse("t", 3600) },
            DirectoryApi.person.server(http.Authentication(DirectoryApi.bearer) { token: String -> token }) { _, id -> Person(id, "Ada") },
        )
        testApp(
            upstream,
            clock = Fixed(Instant.parse("2026-12-24T12:00:00Z")),
            app = { routes(features(config, hikari(config.database), memoryCache(), broker("mem://")) + health) },
        ) {
            assertEquals("Ada", InvitationsApi.find(7).by)
            // In real time: under `runTest` the limit of a check is virtual time, which is over at once while JDBC answers in real time.
            val ready = withContext(Dispatchers.Default) { this@testApp.health.last().let { contextOf<HttpClient>()(Request(GET, ["health", "ready"])) } }
            println("READY ${ready.status.code} ${ready.body.decodeToString()}")
            val virtual = contextOf<HttpClient>()(Request(GET, ["health", "ready"]))
            println("READY under virtual time ${virtual.status.code} ${virtual.body.decodeToString()}")
        }
    }
}
