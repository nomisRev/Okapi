package tickets

import http.Port
import java.net.CookieManager
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.util.concurrent.TimeUnit
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

private class Browser(val site: String) {
    private val cookies = CookieManager()
    private val http = HttpClient.newBuilder().cookieHandler(cookies).version(HttpClient.Version.HTTP_1_1).build()

    fun request(path: String, status: Int? = 200, body: String? = null, origin: String = site): HttpResponse<String> {
        val url = URI(site).resolve(path)
        val builder = HttpRequest.newBuilder(url).timeout(java.time.Duration.ofSeconds(10))
        if (body != null) {
            builder.header("Origin", origin)
                .header("Content-Type", if (body.startsWith("request=")) "application/x-www-form-urlencoded" else "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
        }
        val response = http.send(builder.build(), BodyHandlers.ofString())
        // Match a browser's Cookie header. The JDK otherwise quotes Max-Age cookies as RFC 2965.
        cookies.cookieStore.cookies.forEach { it.version = 0 }
        if (status == null) assertTrue(response.statusCode() in listOf(200, 409))
        else assertEquals(status, response.statusCode(), "${url.path} ${response.body()}")
        return response
    }

    private fun HttpResponse<String>.location() = headers().firstValue("location").get()

    fun login(name: String, tamper: Boolean = false) {
        val start = request("/login", 303)
        assertEquals(listOf("no-store"), start.headers().allValues("Cache-Control"))
        assertEquals(listOf("no-referrer"), start.headers().allValues("Referrer-Policy"))
        val url = start.location()
        assertContains(url, "code_challenge_method=S256")
        val page = request(if (tamper) url.replace("code_challenge=", "code_challenge=x") else url)
        val requestId = Regex("""name="request" value="([^"]+)"""").find(page.body())!!.groupValues[1]
        val auth = URI(url).resolve("/approve").toString()
        val callback = request(auth, 303, "request=$requestId&subject=$name", auth.removeSuffix("/approve")).location()
        if (tamper) {
            request(callback, 400)
            return
        }
        assertEquals("/", request(callback, 303).location())
        request(callback, 400)
        val result = request("/api/show").body()
        assertContains(result, name)
        assertFalse("access_token" in result || "id_token" in result)
    }

    fun stream() = http.send(HttpRequest.newBuilder(URI("$site/api/live")).timeout(java.time.Duration.ofSeconds(10))
        .build(), BodyHandlers.ofInputStream()).also { assertEquals(200, it.statusCode()) }.body()

    fun reserve(seats: Int, status: Int? = 200) = request("/api/holds", status, """{"seats":$seats}""").body()
}

private fun String.key() = Json.parseToJsonElement(this).jsonObject.getValue("key").jsonPrimitive.int

class FestivalTest {
    @Test
    fun `signed login, stream, expiry, ownership, replay and logout over loopback`() = runBlocking(Dispatchers.IO) {
        val time = java.util.concurrent.atomic.AtomicReference(Clock.System.now())
        val clock = object : Clock { override fun now() = time.get() }
        val port = ServerSocket(0).use { Port(it.localPort) }
        festival(port, clock, capacity = 2, ttl = 10.seconds) { shop ->
            val a = Browser(shop.toString())
            val b = Browser(shop.toString())
            assertContains(a.request("/").body(), "Night Tide")
            val script = a.request("/show.js")
            assertContains(script.body(), "/api/live")
            assertEquals("text/javascript", script.headers().firstValue("Content-Type").get().substringBefore(';'))
            assertEquals(listOf("no-cache"), script.headers().allValues("Cache-Control"))
            assertEquals(listOf("nosniff"), script.headers().allValues("X-Content-Type-Options"))
            val css = a.request("/show.css")
            assertContains(css.body(), ".poster")
            assertEquals("text/css", css.headers().firstValue("Content-Type").get().substringBefore(';'))
            assertEquals(listOf("no-store"), a.request("/api/show").headers().allValues("Cache-Control"))
            assertEquals(listOf("no-store"), a.request("/unknown", 404).headers().allValues("Cache-Control"))
            assertContains(a.request("/health/ready").body(), """"prices":true""")
            a.reserve(1, 401)
            a.login("Mira", tamper = true)
            a.reserve(1, 401)
            a.login("Mira")
            b.login("Noah")
            a.request("/api/holds", 403, """{"seats":1}""", "https://foreign.example")
            assertContains(a.reserve(5, 409), "InvalidQuantity")
            a.stream().use { stream ->
                val lines = stream.bufferedReader()
                fun remaining(value: Int) {
                    val line = CompletableFuture.supplyAsync { lines.readLine() }.get(8, TimeUnit.SECONDS)
                    assertEquals(value, Json.decodeFromString<Availability>(line).remaining)
                }
                remaining(2)
                val held = a.reserve(2).key()
                remaining(0)
                assertEquals(held, a.reserve(2).key())
                assertContains(b.reserve(1, 409), "SoldOut")
                b.request("/api/holds/$held/confirm", 404, "")
                b.request("/api/holds/$held/release", 404, "")
                time.updateAndGet { it + 11.seconds }
                remaining(2)
                assertContains(a.request("/api/holds/$held/confirm", 200, "").body(), """"expired":true""")
                val next = b.reserve(1).key()
                remaining(1)
                b.request("/api/holds/$next/release", 204, "")
                remaining(2)
                val key = a.reserve(2).key()
                remaining(0)
                val path = "/api/holds/$key/confirm"
                val receipt = a.request(path, 200, "").body()
                assertContains(receipt, """"cents":5000""")
                assertEquals(receipt, a.request(path, 200, "").body())
                a.request("/api/holds/$key/release", 404, "")
                a.request("/logout", 303, "")
                a.reserve(1, 401)
                Unit
            }
        }
    }

    @Test
    fun `two concurrent buyers cannot both reserve the last seat`() = runBlocking(Dispatchers.IO) {
        val port = ServerSocket(0).use { Port(it.localPort) }
        festival(port, capacity = 1) { shop ->
            val buyers = listOf("Mira", "Noah").map { name -> Browser(shop.toString()).apply { login(name) } }
            val results = buyers.map { buyer ->
                async(Dispatchers.IO) { buyer.reserve(1, status = null) }
            }.awaitAll()
            assertEquals(1, results.count { "SoldOut" in it })
            assertEquals(1, results.count { "key" in it })
        }
    }
}
