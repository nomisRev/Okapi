package http

import arrow.core.raise.recover
import http.Method.GET
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail

class HtmlTest {
    private val source = "<!doctype html><html><body>Café 🌱</body></html>"
    private val page = HtmlDocument(source.encodeToByteString())

    @Test
    fun `html keeps the bytes and requires UTF-8 when a charset is given`() {
        val sent = html.sent(page)
        assertEquals(["Content-Type" to "text/html; charset=utf-8"], sent.headers.build())
        assertEquals(Content(page.bytes), sent.body)
        assertEquals(page, html.read(sent.arrives()))
        assertEquals(page, html.read(message(source, "text/html")))
        assertEquals(page, html.read(message(source)))
        val other = assertFailsWith<Rejected> { html.read(message(source, "text/html; charset=iso-8859-1")) }
        assertEquals(Status.UnsupportedMediaType, other.problems.single().status)
    }

    @Test
    fun `the status distinguishes a page from an HTML error`() = runTest {
        val detail = Endpoint(GET, "users" / Path.int("id"), ok(html), case(Status.NotFound, html))
        val missing = HtmlDocument("<h1>Missing</h1>".encodeToByteString())
        val client = detail.client(HttpClient(routes(detail.server { if (it == 1) page else raise(missing) })))
        assertEquals(["Accept" to "text/html"], detail.encode(1).headers)
        assertEquals(page, recover({ client(1) }) { fail("Unexpected 404") })
        recover({ fail("Expected 404 but received ${client(2)}") }) { assertEquals(missing, it) }
    }

    @Test
    fun `the size limit counts UTF-8 bytes`() = runTest {
        val endpoint = Endpoint(GET, "profile", ok(html.limit(source.length.toLong())))
        val client = endpoint.client(HttpClient(routes(endpoint.server { page })))
        assertEquals(Status.ContentTooLarge, assertFailsWith<Rejected> { client() }.problems.single().status)
    }
}
