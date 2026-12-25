package http.oauth

import arrow.core.raise.Raise
import http.Endpoint
import http.Login
import http.Query
import http.QueryParameters
import http.StepUp
import http.around
import http.stepUp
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
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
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
    private val store = InMemorySessions<User>(clock)

    private inner class App(val sessions: Sessions<User>) {
        val login = OAuthLogin(client, "https://app.example.com/callback", sessions, scopes = ["profile"])
        val me = Endpoint(GET, "me", ok(json<User>()), case(Status.Unauthorized)).secured(sessions.security)
        val handler: HttpHandler = routes(
            login.start(),
            login.callback { tokens -> User("joe", tokens.scopes) },
            sessions.logout(),
            me.server(sessions.authentication(Unit)) { user -> user },
        )
    }

    private val onServer = App(Sessions<User>(store, clock = clock))
    private val inCookie = App(Sessions<User>(keys, clock = clock))

    /** A browser: it keeps the cookies that it is set, and sends them back. */
    private inner class Browser(val handler: HttpHandler) {
        constructor(app: App = onServer) : this(app.handler)

        val cookies = LinkedHashMap<String, String>()
        val set = mutableListOf<String>()

        suspend fun ask(target: String, method: Method = GET, site: String? = null, html: Boolean = false): Response {
            var headers: http.Headers = if (cookies.isEmpty()) http.Headers.Empty else ["Cookie" to cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }]
            if (site != null) headers += "Sec-Fetch-Site" to site
            if (html) headers += "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8"
            val response = handler(requestOrNull(method, target, headers)!!)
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

    private suspend fun Browser.login(returnTo: String = ""): Response = ask(atIssuer(ask("/login$returnTo").headers["Location"]!!))

    @Test
    fun `a user logs in and has a session until logging out`() = runTest {
        val browser = Browser()
        assertEquals(Status.Unauthorized, browser.ask("/me").status)

        val start = browser.ask("/login?return_to=/inbox%3Ftab%3D1")
        assertEquals(Status.SeeOther, start.status)
        val location = start.headers["Location"]!!
        assertEquals(true, location.startsWith("https://id.example.com/authorize?response_type=code&client_id=app&redirect_uri=https%3A%2F%2Fapp.example.com%2Fcallback&state="), location)
        // The browser has an id that says nothing, where no script and no other site reads it, and not for long.
        assertEquals(true, browser.set.single().endsWith("; Max-Age=600; Path=/; Secure; HttpOnly; SameSite=Lax"), browser.set.single())
        assertEquals(setOf("__Host-login"), browser.cookies.keys)
        assertEquals(43, browser.cookies["__Host-login"]!!.length)

        val callback = browser.atIssuer(location)
        val landed = browser.ask(callback)
        assertEquals(Status.SeeOther, landed.status)
        assertEquals("/inbox?tab=1", landed.headers["Location"])
        // The login is over, on the server too, and the session has begun.
        assertEquals(setOf("__Host-session"), browser.cookies.keys)
        assertEquals(true, browser.set.last().endsWith("; Max-Age=86400; Path=/; Secure; HttpOnly; SameSite=Lax"), browser.set.last())
        assertEquals(1, store.size())

        val user = browser.ask("/me")
        assertEquals(Status.Ok, user.status)
        assertEquals("""{"name":"joe","scopes":["profile"]}""", user.body.decodeToString())

        // A login is used once: the same redirect again starts nothing.
        assertEquals(Status.BadRequest, browser.ask(callback).status)

        // Logging out is a POST, and the server forgets the session: a copy of the cookie is of no use.
        val copy = Browser().also { it.cookies += browser.cookies }
        assertEquals(Status.Ok, copy.ask("/me").status)
        assertEquals(Status.MethodNotAllowed, browser.ask("/logout").status)
        // The page of another origin of the same site has the cookie (`SameSite=Lax`), and logs nobody out.
        assertEquals(Status.Forbidden, browser.ask("/logout", POST, site = "same-site").status)
        assertEquals(Status.Ok, browser.ask("/me").status)
        val out = browser.ask("/logout", POST, site = "same-origin")
        assertEquals(Status.SeeOther, out.status)
        assertEquals("/", out.headers["Location"])
        assertEquals(emptySet(), browser.cookies.keys)
        assertEquals(Status.Unauthorized, browser.ask("/me").status)
        assertEquals(Status.Unauthorized, copy.ask("/me").status)
        assertEquals(0, store.size())

        // The form of another site comes without the session, and ends nothing.
        val forced = browser.ask("/logout", POST)
        assertEquals(Status.SeeOther, forced.status)
        assertEquals(emptyList(), forced.headers.all("Set-Cookie"))
    }

    @Test
    fun `the cookie of a session is found among the others and on a line of its own`() = runTest {
        val browser = Browser().also { it.login() }
        val id = browser.cookies["__Host-session"]!!
        // HTTP/2 may send each cookie as a header (RFC 9113, 8.2.3), and other cookies have what they like in them.
        for (headers in listOf<http.Headers>(["Cookie" to "theme=a,b", "Cookie" to "__Host-session=$id"], ["Cookie" to "x=\"1, 2\"; __Host-session=$id; y"])) {
            assertEquals(Status.Ok, onServer.handler(requestOrNull(GET, "/me", headers)!!).status, headers.toString())
        }
        // The description says where the session is.
        assertEquals("apiKey in cookie __Host-session", onServer.sessions.security.toString())
    }

    @Test
    fun `a session ends when it is not used and a day after it began`() = runTest {
        val idle = Browser().also { it.login() }
        clock.instant += 29.minutes
        assertEquals(Status.Ok, idle.ask("/me").status)
        // It was used, so it lives on from then.
        clock.instant += 29.minutes
        assertEquals(Status.Ok, idle.ask("/me").status)
        clock.instant += 30.minutes
        assertEquals(Status.Unauthorized, idle.ask("/me").status)

        // One that is used all the time ends a day after its login.
        val busy = Browser().also { it.login() }
        // What is over leaves the memory when something new comes.
        assertEquals(1, store.size())
        repeat(71) {
            clock.instant += 20.minutes
            assertEquals(Status.Ok, busy.ask("/me").status)
        }
        clock.instant += 20.minutes
        assertEquals(Status.Unauthorized, busy.ask("/me").status)
    }

    @Test
    fun `a login gives a new session and ends the one that was there`() = runTest {
        val browser = Browser().also { it.login() }
        val before = browser.cookies["__Host-session"]!!
        browser.login()
        val after = browser.cookies["__Host-session"]!!
        assertEquals(false, before == after)
        assertEquals(1, store.size())
        assertEquals(Status.Unauthorized, Browser().also { it.cookies["__Host-session"] = before }.ask("/me").status)
        // An id that the server did not give finds nothing, whatever it is.
        for (id in listOf("", "x", "A".repeat(43), "../".repeat(14) + "x", after.dropLast(1) + "!")) {
            assertEquals(Status.Unauthorized, Browser().also { it.cookies["__Host-session"] = id }.ask("/me").status, id)
        }
        // And the id of a login is not one of a session.
        val other = Browser()
        other.ask("/login")
        other.cookies["__Host-session"] = other.cookies["__Host-login"]!!
        assertEquals(Status.Unauthorized, other.ask("/me").status)
    }

    /** A store as one over a table or Redis is: it keeps text, written with the serializer of what is stored. */
    private class TextStore : SessionStore<User> {
        val rows = HashMap<String, String>()
        private val format = Stored.serializer(User.serializer())
        override suspend fun read(key: String): Stored<User>? = rows[key]?.let { Json.decodeFromString(format, it) }
        override suspend fun write(key: String, stored: Stored<User>, until: Instant) { rows[key] = Json.encodeToString(format, stored) }
        override suspend fun extend(key: String, stored: Stored<User>, until: Instant) { if (key in rows) write(key, stored, until) }
        override suspend fun remove(key: String) { rows.remove(key) }
        override suspend fun removeOf(issuer: String, subject: String?, sessionId: String?) {
            rows.values.removeAll { row -> Json.decodeFromString(format, row).owner.let { it != null && it.issuer == issuer && if (sessionId != null) it.sessionId == sessionId else it.subject == subject } }
        }
    }

    @Test
    fun `a session that a logout ended is not written back by a request that read it before`() = runTest {
        // A store whose read is slow: the logout comes between the read of a request and its write.
        val inner = InMemorySessions<User>(clock)
        var between: (suspend () -> Unit)? = null
        val slow = object : SessionStore<User> by inner {
            override suspend fun read(key: String): Stored<User>? = inner.read(key).also { between?.let { run -> between = null; run() } }
        }
        val sessions = Sessions(slow, clock = clock)
        val cookie = sessions.start(User("joe", emptySet())).value
        clock.instant += 10.minutes
        between = { sessions.end(cookie) }
        assertEquals(User("joe", emptySet()), sessions.read(cookie))
        assertEquals(null, sessions.read(cookie))
        assertEquals(0, inner.size())
        // A time without an end is no life of a session.
        assertFailsWith<IllegalArgumentException> { Sessions(inner, lifetime = kotlin.time.Duration.INFINITE, clock = clock) }
    }

    @Test
    fun `a store of one's own keeps what it is given as it likes`() = runTest {
        val text = TextStore()
        val browser = Browser(App(Sessions(text, clock = clock)))
        browser.ask("/login")
        // A login that has not come back yet is kept with the sessions, under a key that is not the id of the browser.
        assertEquals(false, browser.cookies["__Host-login"]!! in text.rows.keys)
        assertEquals(true, text.rows.values.single().startsWith("""{"session":null,"login":{"authorization":"""))
        browser.cookies.clear()
        browser.login()
        assertEquals(listOf("""{"session":{"name":"joe","scopes":["profile"]},"login":null,"ends":1798113600,"seen":1798027200}"""), text.rows.values.filter { "joe" in it })
        assertEquals(Status.Ok, browser.ask("/me").status)
    }

    @Test
    fun `sessions are kept in the cookie itself when they are told to`() = runTest {
        val browser = Browser(inCookie)
        assertEquals("/inbox", browser.login("?return_to=/inbox").headers["Location"])
        assertEquals(setOf("__Host-session"), browser.cookies.keys)
        assertEquals(true, browser.cookies["__Host-session"]!!.length > 43)
        assertEquals("""{"name":"joe","scopes":["profile"]}""", browser.ask("/me").body.decodeToString())
        assertEquals(0, store.size())
        // It ends by its time, and for this browser by logging out.
        clock.instant += 24.hours
        assertEquals(Status.Unauthorized, browser.ask("/me").status)
        clock.instant -= 1.minutes
        assertEquals(Status.Ok, browser.ask("/me").status)
        browser.ask("/logout", POST)
        assertEquals(Status.Unauthorized, browser.ask("/me").status)
    }

    /** A client whose issuer says how the user logged in, as `OpenIdClient` reads it from an ID token. */
    private inner class Telling(var gives: Login?) : LoginClient<Tokens> {
        val asked = mutableListOf<StepUp?>()

        context(_: Raise<OAuthProblem>)
        override suspend fun authorization(redirectUri: String, scopes: Set<String>, parameters: QueryParameters): Authorization =
            client.authorization(redirectUri, scopes, parameters).also { asked += null }

        context(_: Raise<OAuthProblem>)
        override suspend fun authorization(redirectUri: String, scopes: Set<String>, parameters: QueryParameters, stepUp: StepUp): Authorization =
            client.authorization(redirectUri, scopes, parameters).also { asked += stepUp }

        context(_: Raise<OAuthProblem>)
        override suspend fun exchange(authorization: Authorization, callback: Callback): Tokens = client.exchange(authorization, callback)

        override fun login(result: Tokens): Login? = gives
    }

    @Test
    fun `a page sends a browser to log in and a page with a step-up to log in as it asks`() = runTest {
        val recently = Clock.System.now() - 1.minutes
        val telling = Telling(Login("urn:pwd", recently))
        val stepUp = StepUp(acr = ["urn:mfa", "urn:key"], maxAge = 5.minutes)
        // The session says nothing of the login: it is kept beside it, in the store and in the cookie alike.
        for (sessions in listOf(Sessions<User>(InMemorySessions(clock), clock = clock), Sessions<User>(keys, clock = clock))) {
            telling.gives = Login("urn:pwd", recently)
            telling.asked.clear()
            val login = OAuthLogin(telling, "https://app.example.com/callback", sessions)
            val users = sessions.authentication(Unit)
            val inbox = Endpoint(GET, "inbox", ok(json<String>()), case(Status.Unauthorized)).secured(sessions.security)
            val settings = Endpoint(GET, "settings", ok(json<String>()), case(Status.Unauthorized)) { Query.string("tab") }.secured(sessions.security).stepUp(stepUp)
            val browser = Browser(
                routes(
                    listOf(login.start(), login.callback { User("joe", emptySet()) }) +
                        listOf(inbox.server(users) { "inbox" }, settings.server(users) { _, tab -> tab }).around(login.orLogin()),
                ),
            )

            // A browser without a session is sent to the issuer, and comes back to the page.
            val toLogin = browser.ask("/inbox", html = true)
            assertEquals(Status.SeeOther, toLogin.status)
            assertEquals(true, toLogin.headers["Location"]!!.startsWith("https://id.example.com/authorize?"), toLogin.headers["Location"])
            assertEquals("/inbox", browser.ask(browser.atIssuer(toLogin.headers["Location"]!!)).headers["Location"])
            assertEquals("\"inbox\"", browser.ask("/inbox", html = true).body.decodeToString())
            assertEquals(listOf<StepUp?>(null), telling.asked)

            // The session is not enough for a page that asks for more: the issuer is asked for the login that the page needs.
            val again = browser.ask("/settings?tab=keys&x=1", html = true)
            assertEquals(Status.SeeOther, again.status)
            assertEquals(listOf(null, stepUp), telling.asked)
            // A script is told, and is not sent to a page of the issuer.
            assertEquals(Status.Unauthorized, browser.ask("/settings?tab=keys").status)

            // An issuer that gives the login it had is not asked in a circle: the login fails, and the session stays what it was.
            val weak = browser.ask(browser.atIssuer(again.headers["Location"]!!))
            assertEquals(Status.BadRequest, weak.status)
            assertEquals("The login is not the one that this page asks for.", weak.body.decodeToString())
            assertEquals("\"inbox\"", browser.ask("/inbox").body.decodeToString())
            // So does one that is of the class but too long ago, and one of which the issuer says nothing.
            for (given in listOf(Login("urn:key", recently - 1.hours), Login("urn:key"), null)) {
                telling.gives = given
                val stale = browser.ask(browser.atIssuer(browser.ask("/settings?tab=keys", html = true).headers["Location"]!!))
                assertEquals(Status.BadRequest, stale.status, "$given")
            }

            // The login that the page asks for lands on the page, which takes it.
            telling.gives = Login("urn:key", recently)
            val strong = browser.ask(browser.atIssuer(browser.ask("/settings?tab=keys&x=1", html = true).headers["Location"]!!))
            assertEquals("/settings?tab=keys&x=1", strong.headers["Location"])
            assertEquals("\"keys\"", browser.ask("/settings?tab=keys&x=1", html = true).body.decodeToString())
        }

        // A client that cannot check a login does not start one that asks, and a session that was started by hand has no login behind it.
        val sessions = Sessions<User>(InMemorySessions(clock), clock = clock)
        val page = Endpoint(GET, "settings", ok(json<String>()), case(Status.Unauthorized)).secured(sessions.security).stepUp(stepUp)
        val plain = Browser(routes(page.server(sessions.authentication(Unit)) { "in" }.around(OAuthLogin(client, "https://app.example.com/callback", sessions).orLogin())))
        assertEquals(Status.BadGateway, plain.ask("/settings", html = true).status)
        plain.cookies["__Host-session"] = sessions.start(User("joe", emptySet())).value
        assertEquals(Status.Unauthorized, plain.ask("/settings").status)
        plain.cookies["__Host-session"] = sessions.start(User("joe", emptySet()), login = Login("urn:mfa", recently)).value
        assertEquals("\"in\"", plain.ask("/settings").body.decodeToString())
    }

    @Test
    fun `a login answers 502 when the issuer cannot be asked`() = runTest {
        val away = OAuthClient(HttpClient { Response(Status.ServiceUnavailable) }, "https://id.example.com", ClientAuthentication.Basic("app", "s"))
        val app = routes(OAuthLogin(away, "https://app.example.com/callback", Sessions<User>(store, clock = clock)).start())
        val response = app(requestOrNull(GET, "/login")!!)
        assertEquals(Status.BadGateway, response.status)
        assertEquals("The login is not available now.", response.body.decodeToString())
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
        val forged = Browser(inCookie)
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
}
