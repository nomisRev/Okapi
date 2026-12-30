package http

import arrow.core.Either
import arrow.core.raise.either
import http.Method.GET
import http.Method.POST
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class CookiesTest {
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
    }

    // ---- A cookie as a part of a request

    private val theme = Endpoint(GET, "theme", ok(text())) { Parts.Pair(Cookie.string("theme").default("light"), Cookie.int("visits").optional()) }
    private val server = routes(theme.server { [theme, visits] -> "$theme $visits" })

    private suspend fun ask(vararg headers: Pair<String, String>): String =
        server(requestOrNull(GET, "/theme", Headers.of(*headers))!!).let { "${it.status.code} ${it.body.decodeToString()}" }

    @Test
    fun `a cookie is a part of a request by its name`() = runTest {
        assertEquals("200 light null", ask())
        assertEquals("200 dark 3", ask("Cookie" to "other=1; theme=dark; visits=3"))
        // HTTP/2 may send each cookie as a header of its own (RFC 9113, 8.2.3).
        assertEquals("200 dark 3", ask("Cookie" to "theme=dark", "cookie" to "visits=3"))
        // Of a name that comes twice, the first (RFC 6265, 5.4). A name is its letters, in their case.
        assertEquals("200 dark null", ask("Cookie" to "theme=dark; theme=pink; Visits=3"))
        assertEquals("400 cookie 'visits': \"many\" is not an integer", ask("Cookie" to "visits=many").substringBefore('\n'))
    }

    @Test
    fun `a client writes its cookies in one header`() = runTest {
        val seen = mutableListOf<Headers>()
        val client = HttpClient { request -> seen += request.headers; server(request) }
        val call: suspend (Pair<String, Int?>) -> String = theme.client(client)
        assertEquals("dark 3", call("dark" to 3))
        assertEquals(listOf("theme=dark; visits=3"), seen.last().all("Cookie"))
        assertEquals("dark null", call("dark" to null))
        assertEquals(listOf("theme=dark"), seen.last().all("Cookie"))
        // A value that would be the start of another cookie is not sent.
        assertFailsWith<IllegalArgumentException> { call("dark; admin=1" to null) }
        assertFailsWith<IllegalArgumentException> { Cookie.string("a b") }
    }

    @Test
    fun `an endpoint is secured with a cookie`() = runTest {
        val session = Security.apiKey(Cookie.string("session"))
        val me = Endpoint(GET, "me", ok(text()), case(Status.Unauthorized)).secured(session)
        val app = routes(me.server(Authentication(session, { Status.Unauthorized }) { id -> if (id == "s-1") "joe" else raise(Status.Unauthorized) }) { user -> user })
        assertEquals(Status.Unauthorized, app(requestOrNull(GET, "/me")!!).status)
        assertEquals(Status.Unauthorized, app(requestOrNull(GET, "/me", ["Cookie" to "session=s-2"])!!).status)
        assertEquals("joe", app(requestOrNull(GET, "/me", ["Cookie" to "a=b; session=s-1"])!!).body.decodeToString())
        val client = HttpClient(app).with(session) { "s-1" }
        assertEquals(Either.Right("joe"), either<Status.Unauthorized, String> { context(client) { me() } })
        assertEquals("apiKey in cookie session", session.toString())
    }

    @Test
    fun `a response sets cookies each in a header of its own and a client reads them back`() = runTest {
        val login = Endpoint(POST, "login", case(Status.SeeOther, Parts.Pair(Header.string("Location"), setCookies)))
        val set = listOf(SetCookie("__Host-session", "s-1", 1.minutes), SetCookie("theme", "dark", path = "/app", domain = "example.com", secure = false, httpOnly = false, sameSite = SameSite.Strict))
        val app = routes(login.server { "/" to set })
        val response = app(requestOrNull(POST, "/login")!!)
        assertEquals(
            listOf("__Host-session=s-1; Max-Age=60; Path=/; Secure; HttpOnly; SameSite=Lax", "theme=dark; Domain=example.com; Path=/app; SameSite=Strict"),
            response.headers.all("Set-Cookie"),
        )
        val call: suspend () -> Pair<String, List<SetCookie>> = login.client(HttpClient(app))
        assertEquals("/" to set, call())
        // What another server sets is read as it says it: a date with its comma, attributes in any case, and those that it leaves out.
        val other = HttpClient { Response(Status.SeeOther, ["Location" to "/", "Set-Cookie" to "id=7; expires=Wed, 21 Oct 2026 07:28:00 GMT; SECURE; samesite=none; Domain=.example.com", "Set-Cookie" to "a=b"]) }
        val read: suspend () -> Pair<String, List<SetCookie>> = login.client(other)
        assertEquals(
            listOf(SetCookie("id", "7", path = null, domain = "example.com", httpOnly = false, sameSite = SameSite.None), SetCookie("a", "b", path = null, secure = false, httpOnly = false, sameSite = null)),
            read().second,
        )
        // A value in quotes is a value, and a `Max-Age` that is no number is not there (RFC 6265, 4.1.1 and 5.2.2).
        val loose = HttpClient { Response(Status.SeeOther, ["Location" to "/", "Set-Cookie" to "q=\"v\"; Max-Age=soon; Path=/"]) }
        assertEquals(listOf(SetCookie("q", "\"v\"", secure = false, httpOnly = false, sameSite = null)), login.client(loose)().second)
        // What another server wrote is read as a browser reads it (RFC 6265, 5.2), and a server here does not write it (4.1.1).
        val foreign = HttpClient { Response(Status.SeeOther, ["Location" to "/", "Set-Cookie" to "seen=Mon, 21 Dec; Path=/"]) }
        val theirs = login.client(foreign)().second.single()
        assertEquals("Mon, 21 Dec", theirs.value)
        assertFailsWith<IllegalArgumentException> { theirs.render() }
        val broken = HttpClient { Response(Status.SeeOther, ["Location" to "/", "Set-Cookie" to "novalue"]) }
        assertFailsWith<Rejected> { login.client(broken)() }
        assertEquals("a=1", SetCookie("a", "1", path = null, secure = false, httpOnly = false, sameSite = null).render())
    }
}
