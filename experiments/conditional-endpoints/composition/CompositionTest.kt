package comparison

import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class CompositionTest {
    private val stale = Conditions(ifMatch = EntityTags(EntityTag.strong("v0")))

    @Test
    fun `the custom 200 carries language and 304 reuses its validators without rendering`() = runTest {
        val store = Store()
        val client = HttpClient(routes(customRoute(store)))
        val send = custom.client(client)
        val first = assertIs<ReadReply.Fresh>(either { send(ReadRequest(flowers)) }.getOrNull())
        assertEquals(expected, first.value)
        assertEquals("en", first.language)
        val tag = EntityTag.weak("flowers-tulip-1")
        assertEquals(tag, first.metadata.validators.tag)
        val check = Conditions.revalidate(first.metadata.validators)
        val same = assertIs<ReadReply.Same>(either { send(ReadRequest(flowers, check)) }.getOrNull())
        assertEquals(tag, same.metadata.validators.tag)
        assertEquals(first.metadata.vary, same.metadata.vary)
        assertContains(same.metadata.vary, "Accept-Encoding")
        assertEquals(1, store.renders)
        assertEquals(2, store.closed)
    }

    @Test
    fun `412 is raised with the current revision and a missing shop still raises 404 first`() = runTest {
        val store = Store()
        val send = custom.client(HttpClient(routes(customRoute(store))))
        assertEquals(ReadError.Changed("flowers-tulip-1"), either { send(ReadRequest(flowers, stale)) }.leftOrNull())
        assertEquals(ReadError.Missing, either { send(ReadRequest(Selection("missing"), stale)) }.leftOrNull())
        assertEquals(0, store.renders)
        assertEquals(2, store.closed)
    }

    @Test
    fun `a cached ordinary read returns only the value`() = runTest {
        val store = Store()
        val read = readCatalogue(HttpClient(routes(customRoute(store))).with(cache()))
        repeat(2) { assertEquals(expected, either { read(flowers) }.getOrNull()) }
        assertEquals(1, store.lookups)
        assertEquals(1, store.renders)
    }

    @Test
    fun `the same endpoint cannot also declare 412 as a success`() {
        val error = assertFailsWith<IllegalStateException> {
            Endpoint(Method.GET, path, conditional(json<Catalogue>()), readErrors) { shop ->
                withConditions(Parts.Selection(shop = shop, language = language))
            }
        }
        assertContains(error.message.orEmpty(), "both a success and an error")
    }

    @Test
    fun `the responder keeps negotiation ahead of validation`() = runTest {
        val store = Store()
        val app = routes(customRoute(store))
        val response = app(Request(Method.GET, ["catalogues", "flowers"],
            headers = ["Accept-Encoding" to "identity;q=0, *;q=0", "If-None-Match" to "*"]))
        assertEquals(Status.NotAcceptable, response.status)
        assertEquals(0, store.renders)
    }

    @Test
    fun `the operation describes the custom fields and all statuses`() {
        val document = openApi(ApiInfo("Shops", "1"), [custom]).toString()
        for (name in ["Content-Language", "X-Current-Revision", "ETag", "If-Match", "Catalogue in the selected language",
                      "200", "304", "412", "406", "404"]) assertContains(document, name)
    }
}
