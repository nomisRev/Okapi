package tickets

import arrow.core.raise.either
import http.*
import http.oauth.ClientAuthentication
import io.github.nomisrev.jwt.*
import kotlin.test.*
import kotlin.time.Clock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import observation.*

private const val issuer = "https://id.example"
private val shop = Origin("https://tickets.example")

private fun Response.cookie() = headers.all("Set-Cookie").single { "Max-Age=0;" !in it }.substringBefore(';')

class LoginTest {
    @Test
    fun `a generated staff client preserves the credential sending policy`() = runTest {
        var attempts = 0
        val users = Authentication(staffToken, unauthenticated = { "Missing token" }) { token ->
            attempts++
            if (token != "fresh") raise("Expired")
            token
        }
        val server = routes(Staff.lookup.server(users) { _, key -> Ticket(key, 1, 2500L, true) })
        val staff = Staff.client(HttpClient(server).sending(staffToken) { call ->
            val first = call.send("expired")
            if (first.status == Status.Unauthorized) call.send("fresh") else first
        })
        assertEquals(7, either { staff.lookup(7) }.getOrNull()?.key)
        assertEquals(2, attempts)
    }

    @Test
    fun `a signed login admits the buyer and logout closes checkout`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, "tickets")
        var nonce: String? = null
        fun reply(body: String) = Response(Status.Ok, ["Content-Type" to "application/json"], Content(body))
        val provider: HttpHandler = { request ->
            when (request.target()) {
                "/.well-known/openid-configuration" -> reply("""{"issuer":"$issuer","authorization_endpoint":"$issuer/login","token_endpoint":"$issuer/token","jwks_uri":"$issuer/keys"}""")
                "/keys" -> reply(jwkSet(key).toString())
                "/token" -> {
                    val now = Clock.System.now().epochSeconds
                    val token = Jwt.sign(JsonObject.serializer(), buildJsonObject {
                        put("iss", issuer)
                        put("aud", "tickets")
                        put("sub", "buyer")
                        put("iat", now)
                        put("exp", now + 300)
                        put("nonce", nonce!!)
                    }, key, "JWT")
                    reply("""{"access_token":"sample","token_type":"Bearer","id_token":"$token"}""")
                }
                else -> error("Unexpected issuer request")
            }
        }
        val pricing = Origin("https://prices.example")
        val office = Origin("https://office.example")
        var bookings = 0
        val upstream = upstreams(
            Origin(issuer) to provider,
            pricing to routes(Prices.quote.server { 2500 }),
            office to routes(
                Office.available.server { 2 },
                Office.reserve.server { order ->
                    bookings++
                    Ticket(order.key, order.seats, 5000L, false)
                },
                Office.confirm.server { Ticket(it, 2, 5000L, true) },
            ),
        )
        val app = signedIn(pricing, office, issuer, ClientAuthentication.Basic("tickets", "example"), "$shop/callback")
        val trace = app.record(upstream = upstream) {
            val browser = contextOf<HttpClient>()
            suspend fun checkout(session: String): Status {
                val order = book.encode(2)
                return browser(order.copy(origin = shop, headers = order.headers + ("Cookie" to session) +
                    ("Origin" to shop.toString()))).status
            }
            assertEquals(Status.Unauthorized, checkout("session=missing"))
            val start = browser(Request(Method.GET, ["tickets"], origin = shop, headers = ["Accept" to "text/html"]))
            assertEquals(Status.SeeOther, start.status)
            val sent = requestOrNull(Method.GET, start.headers["Location"]!!)!!
            assertEquals(Origin(issuer), sent.origin)
            nonce = sent.query["nonce"]
            val callback = requestOrNull(Method.GET, "/callback?code=example&state=${sent.query["state"]}",
                ["Cookie" to start.cookie()], origin = shop)!!
            val back = browser(callback)
            assertEquals(Status.SeeOther, back.status)
            assertEquals("/tickets", back.headers["Location"])
            val session = back.cookie()
            assertEquals(Status.BadRequest, browser(callback).status)
            assertEquals(Status.Ok, browser(Request(Method.GET, ["tickets"], headers = ["Cookie" to session], origin = shop)).status)
            assertEquals(Status.Ok, checkout(session))
            assertEquals(Status.SeeOther, browser(Request(Method.POST, ["logout"], origin = shop,
                headers = ["Cookie" to session, "Origin" to shop.toString()])).status)
            assertEquals(Status.Unauthorized, checkout(session))
            assertEquals(1, bookings)
        }
        assertTrue(trace.unrouted().isEmpty())
        assertEquals(1, trace.client(Office.confirm).size)
    }
}
