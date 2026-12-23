package http.oauth

import http.Endpoint
import http.HttpClient
import http.HttpHandler
import http.Method
import http.Method.GET
import http.Method.POST
import http.Response
import http.Status
import http.case
import http.decodeToString
import http.json
import http.ok
import http.requestOrNull
import http.routes
import http.secured
import http.server
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class LoginTest {
    @Serializable
    data class User(val name: String, val scopes: Set<String>)

    private class Now(var instant: Instant) : Clock {
        override fun now(): Instant = instant
    }

    private val clock = Now(Instant.parse("2026-12-23T12:00:00Z"))
    private val keys = CookieKeys(CookieKeys.generate())
    private val issuer = Issuer()
    private val client = OAuthClient(HttpClient(issuer.handler), ClientAuthentication.Basic("app", "s3cr:t %"), authorizationUrl = "https://id.example.com/authorize", issuer = "https://id.example.com")

    // ---- The whole application: three lines of login, and an endpoint that only a user reads.
    private val sessions = Sessions<User>(keys, clock = clock)
    private val login = OAuthLogin(client, "https://app.example.com/callback", keys, scopes = ["openid"], clock = clock)
    private val me = Endpoint(GET, "me", ok(json<User>()), case(Status.Unauthorized)).secured(sessions.security)
    private val app: HttpHandler = routes(
        login.start(),
        login.callback(sessions) { tokens -> User("joe", tokens.scopes) },
        sessions.logout(),
        me.server(sessions.authentication(Unit)) { user -> user },
    )

    /** A browser: it keeps the cookies that it is set, and sends them back. */
    private inner class Browser {
        val cookies = LinkedHashMap<String, String>()
        val set = mutableListOf<String>()

        suspend fun ask(target: String, method: Method = GET): Response {
            val headers: http.Headers = if (cookies.isEmpty()) http.Headers.Empty else ["Cookie" to cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }]
            val response = app(requestOrNull(method, target, headers)!!)
            for (cookie in response.headers.all("Set-Cookie")) {
                set += cookie
                val [name, value] = cookie.substringBefore(';').split('=', limit = 2)
                if ("Max-Age=0;" in cookie) cookies.remove(name) else cookies[name] = value
            }
            return response
        }

        /** The user logs in at the issuer, which sends the browser back with a code. */
        fun atIssuer(location: String): String {
            val sent = requestOrNull(GET, location)!!
            val code = issuer.login(sent.query["code_challenge"]!!, sent.query["redirect_uri"]!!, sent.query["scope"].scopes())
            return "/callback?code=$code&state=${sent.query["state"]}&iss=https%3A%2F%2Fid.example.com"
        }
    }

    @Test
    fun `a user logs in and has a session until logging out`() = runTest {
        val browser = Browser()
        assertEquals(Status.Unauthorized, browser.ask("/me").status)

        val start = browser.ask("/login?return_to=/inbox%3Ftab%3D1")
        assertEquals(Status.SeeOther, start.status)
        val location = start.headers["Location"]!!
        assertEquals(true, location.startsWith("https://id.example.com/authorize?response_type=code&client_id=app&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback&state="), location)
        // The login is kept by the browser, where no script and no other site reads it, and not for long.
        assertEquals(true, browser.set.single().endsWith("; Max-Age=600; Path=/; Secure; HttpOnly; SameSite=Lax"), browser.set.single())
        assertEquals(setOf("__Host-login"), browser.cookies.keys)

        val landed = browser.ask(browser.atIssuer(location))
        assertEquals(Status.SeeOther, landed.status)
        assertEquals("/inbox?tab=1", landed.headers["Location"])
        // The login is over, and the session has begun.
        assertEquals(setOf("__Host-session"), browser.cookies.keys)
        assertEquals(true, browser.set.last().endsWith("; Max-Age=86400; Path=/; Secure; HttpOnly; SameSite=Lax"), browser.set.last())

        val user = browser.ask("/me")
        assertEquals(Status.Ok, user.status)
        assertEquals("""{"name":"joe","scopes":["openid"]}""", user.body.decodeToString())

        // A session ends by its time.
        clock.instant += 24.hours
        assertEquals(Status.Unauthorized, browser.ask("/me").status)
        clock.instant -= 1.minutes
        assertEquals(Status.Ok, browser.ask("/me").status)

        // And by logging out, which is a POST.
        assertEquals(Status.MethodNotAllowed, browser.ask("/logout").status)
        val out = browser.ask("/logout", POST)
        assertEquals(Status.SeeOther, out.status)
        assertEquals("/", out.headers["Location"])
        assertEquals(emptySet(), browser.cookies.keys)
        assertEquals(Status.Unauthorized, browser.ask("/me").status)

        // The form of another site comes without the session, and ends nothing.
        val forced = browser.ask("/logout", POST)
        assertEquals(Status.SeeOther, forced.status)
        assertEquals(emptyList(), forced.headers.all("Set-Cookie"))
    }

    @Test
    fun `a login lands only on this site`() = runTest {
        for (target in listOf("https://evil.example.com/", "//evil.example.com", "/\\evil.example.com", "inbox", "/%09/evil.example.com", "/%0A/evil.example.com", "/%0D%0ASet-Cookie:%20a=b", "/%C3%A9")) {
            val browser = Browser()
            val start = browser.ask("/login?return_to=" + target.replace("/", "%2F").replace(":", "%3A").replace("\\", "%5C"))
            assertEquals("/", browser.ask(browser.atIssuer(start.headers["Location"]!!)).headers["Location"], target)
        }
        val browser = Browser()
        assertEquals("/", browser.ask(browser.atIssuer(browser.ask("/login").headers["Location"]!!)).headers["Location"])
    }

    @Test
    fun `a callback that is not the answer to the login of this browser starts no session`() = runTest {
        suspend fun refused(browser: Browser, target: String, said: String) {
            val response = browser.ask(target)
            assertEquals(Status.BadRequest, response.status, target)
            assertEquals(said, response.body.decodeToString())
            assertEquals(false, "__Host-session" in browser.cookies)
        }
        // No login was started here: the link of somebody else's login.
        val victim = Browser()
        val attacker = Browser()
        val theirs = attacker.atIssuer(attacker.ask("/login").headers["Location"]!!)
        refused(victim, theirs, "The login took too long, or was not started in this browser. Start again.")
        // A login was started here, and the callback is of another one.
        victim.ask("/login")
        refused(victim, theirs, "This is not the answer to your login. Start again.")
        // The user said no at the issuer.
        val state = requestOrNull(GET, victim.ask("/login").headers["Location"]!!)!!.query["state"]
        refused(victim, "/callback?error=access_denied&state=$state", "The login was refused.")
        // The issuer does not know the code.
        refused(victim, "/callback?code=guess&state=$state", "The login failed: invalid_grant.")
        // The user took longer than the login is kept.
        val slow = Browser()
        val callback = slow.atIssuer(slow.ask("/login").headers["Location"]!!)
        clock.instant += 10.minutes
        refused(slow, callback, "The login took too long, or was not started in this browser. Start again.")
        // A cookie that the server did not make.
        val forged = Browser()
        val answer = forged.atIssuer(forged.ask("/login").headers["Location"]!!)
        forged.cookies["__Host-login"] = forged.cookies["__Host-login"]!!.let { it.dropLast(1) + if (it.last() == 'A') 'B' else 'A' }
        refused(forged, answer, "The login took too long, or was not started in this browser. Start again.")
    }

    // ---- What seals a cookie

    @Test
    fun `a sealed cookie is read by who has its key and under its name and in its time`() = runTest {
        val old = CookieKeys.generate()
        val before = SealedCookie("a", CookieKeys(old), User.serializer(), 1.hours, clock = clock)
        val joe = User("joe", setOf("x"))
        val cookie = before.set(joe)
        assertEquals("__Host-a", cookie.name)
        assertEquals(false, "joe" in cookie.value)
        val header = "other=1; ${cookie.name}=${cookie.value}"
        assertEquals(joe, before.read(header))
        // Two cookies of one value are not the same text.
        assertEquals(false, before.set(joe).value == cookie.value)

        // A new key seals, and the old one still opens.
        val fresh = CookieKeys.generate()
        val after = SealedCookie("a", CookieKeys(fresh, old), User.serializer(), 1.hours, clock = clock)
        assertEquals(joe, after.read(header))
        assertEquals(null, before.read("__Host-a=${after.set(joe).value}"))

        // Another key, another name, another time, and what is no cookie of ours at all.
        assertEquals(null, SealedCookie("a", CookieKeys(fresh), User.serializer(), 1.hours, clock = clock).read(header))
        assertEquals(null, SealedCookie("b", CookieKeys(old), User.serializer(), 1.hours, clock = clock).read("__Host-b=${cookie.value}"))
        assertEquals(null, before.read("__Host-a=!!"))
        assertEquals(null, before.read("__Host-a="))
        assertEquals(null, before.read(null))
        clock.instant += 1.hours
        assertEquals(null, before.read(header))

        // What a browser would drop is refused when it is made.
        assertFailsWith<IllegalStateException> { before.set(User("x".repeat(4000), emptySet())) }
        // Without TLS the name has no prefix, and the cookie is not marked secure.
        val plain = SealedCookie("a", CookieKeys(old), User.serializer(), 1.hours, secure = false, clock = clock).set(joe)
        assertEquals(true, plain.render().startsWith("a=") && plain.render().endsWith("; Max-Age=3600; Path=/; HttpOnly; SameSite=Lax"), plain.render())
    }

    @Test
    fun `cookies are read and written as the standard says`() {
        assertEquals(mapOf("a" to "1", "b" to "x=y", "c" to "\"quoted\""), cookies("a=1; b=x=y;\tc=\"quoted\" ; a=2; novalue; =x"))
        // No other character than a space and a tab is taken off a name, so nothing passes for a `__Host-` cookie.
        assertEquals("VICTIM", cookies("\u00A0__Host-session=ATTACKER; \u000B__Host-session=X; __Host-session=VICTIM")["__Host-session"])
        assertEquals("a=1; Max-Age=1; Path=/; Secure; HttpOnly; SameSite=Lax", SetCookie("a", "1", 500.milliseconds).render())
        assertFailsWith<IllegalArgumentException> { SetCookie("a", "1", path = "/; Domain=evil.example.com") }
        assertFailsWith<IllegalArgumentException> { SetCookie("a", "1", domain = "x\r\nSet-Cookie: b=c") }
        assertFailsWith<IllegalArgumentException> { SetCookie("__host-a", "1", domain = "example.com") }
        assertFailsWith<IllegalArgumentException> { SetCookie("__Secure-a", "1", secure = false) }
        assertEquals(emptyMap(), cookies(null))
        assertEquals("id=7; Max-Age=60; Domain=example.com; Path=/app; SameSite=Strict", SetCookie("id", "7", 1.minutes, "/app", "example.com", secure = false, httpOnly = false, sameSite = SameSite.Strict).render())
        assertFailsWith<IllegalArgumentException> { SetCookie("a b", "1") }
        assertFailsWith<IllegalArgumentException> { SetCookie("a", "1;2") }
        assertFailsWith<IllegalArgumentException> { SetCookie("__Host-a", "1", path = "/app") }
        assertFailsWith<IllegalArgumentException> { SetCookie("a", "1", secure = false, sameSite = SameSite.None) }
        assertFailsWith<IllegalArgumentException> { CookieKeys(ByteArray(16)) }
    }
}
