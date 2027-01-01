package pages

import arrow.core.raise.recover
import arrow.fx.coroutines.resourceScope
import http.HttpClient
import http.Method.GET
import http.Method.HEAD
import http.Status
import http.client
import http.decodeToString
import http.netty.nettyClient
import http.netty.nettyServer
import http.requestOrNull
import http.routes
import http.server
import http.toByteString
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.runBlocking
import kotlinx.io.bytestring.decodeToString
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.fail

class PagesTest {
    private suspend fun visit(client: HttpClient) {
        val get = detail.client(client)
        val profile = recover({ get(1) }) { fail("Unexpected 404") }.bytes.decodeToString()
        assertContains(profile, "<h1>Zoë &amp; Ada</h1>")
        val link = profile.substringAfter("href=\"").substringBefore('"')
        assertEquals("/search?q=Zo%C3%AB%20%26%20Ada", link)
        val search = client(assertNotNull(requestOrNull(GET, link)))
        assertEquals(Status.Ok, search.status)
        val results = search.body.decodeToString()
        assertContains(results, "Results for Zoë &amp; Ada")
        assertContains(results, "href=\"/users/1\"")
        recover({ fail("Expected 404 but received ${get(99)}") }) { missing ->
            assertContains(missing.bytes.decodeToString(), "No user with ID 99")
        }
    }

    @Test
    fun `the links and both pages work in memory`() = runBlocking {
        visit(HttpClient(pages))
    }

    @Test
    fun `Netty serves the same pages and sends only the length on HEAD`() = runBlocking {
        resourceScope {
            val server = nettyServer(pages, host = "127.0.0.1")
            val client = nettyClient("http://127.0.0.1:${server.port}")
            visit(client)

            val request = detail.encode(1)
            val get = client(request)
            val head = client(request.copy(method = HEAD))
            val size = get.body.toByteString().size.toString()
            assertEquals(Status.Ok, head.status)
            assertEquals(size, get.headers["Content-Length"])
            assertEquals(size, head.headers["Content-Length"])
            assertEquals(0, head.body.toByteString().size)
        }
    }

    @Test
    fun `a render failure after the heading sends no partial page`() = runBlocking {
        val failure = IllegalStateException("broken results")
        val users = object : AbstractList<User>() {
            override val size = 1
            override fun get(index: Int): User = throw failure
        }
        val broken = routes(search.server { query -> results(Results(query, users)) })
        resourceScope {
            val errors = CoroutineExceptionHandler { _, cause -> if (cause !== failure) throw cause }
            val server = nettyServer(broken, host = "127.0.0.1", context = errors)
            val response = nettyClient("http://127.0.0.1:${server.port}")(search.encode("Ada"))
            assertEquals(Status.InternalServerError, response.status)
            assertEquals(0, response.body.toByteString().size)
        }
    }
}
