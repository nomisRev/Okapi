package versioned

import arrow.core.raise.either
import comparison.*
import http.*
import http.cache.*
import http.cache.experiment.Representation
import http.cache.experiment.direct.*
import http.cache.experiment.versioned as deferred
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import products.*

class VersionedTest {
    private val id: Long = 1
    private val product = Product(id, "Keyboard", 1)
    private val exists = Conditions(ifNoneMatch = EntityTags.Any)
    private val shop = Selection("flowers")

    @Test
    fun `all four interpretations use the same request and explicit client`() = runTest {
        val events = mutableListOf<Decision>()
        var queries = 0
        val products = object : Products {
            override suspend fun find(id: Long): Product? {
                queries++
                return product.takeIf { it.id == id }
            }
            override suspend fun rename(id: Long, name: String, expected: Int): UpdateProduct = error("GET only")
        }
        for (route in [readRoute(products), adapted(products), automatic(products), explicit(products) { events.add(it) }]) {
            assertSame(getProduct, route.operation)
            val read = getProduct.conditionalClient(HttpClient(routes(route)))
            val first = assertIs<Conditional.Found<Product>>(either { read(id, Conditions()) }.getOrNull())
            assertEquals(product, first.value)
            assertEquals(60.seconds, first.metadata.control.maxAge)
            val validation = Conditions.revalidate(first.metadata.validators)
            val second = assertIs<Conditional.NotModified>(either { read(id, validation) }.getOrNull())
            assertEquals(EntityTag.strong("v1"), second.metadata.validators.tag)
            val stale = Conditions(ifMatch = EntityTags(EntityTag.strong("v0")))
            assertEquals(Conditional.PreconditionFailed, either { read(id, stale) }.getOrNull())
            assertEquals(Missing, either { read(id + 1, exists) }.leftOrNull())
        }
        assertEquals(16, queries)
        assertEquals(listOf(Decision.Proceed, Decision.NotModified, Decision.PreconditionFailed), events)
    }

    @Test
    fun `a materialized model costs a render on a hit and a scoped call skips it`() = runTest {
        val eager = Store()
        val adapter = direct.server(
            versioned(metadata = { input, catalogue ->
                val tag = EntityTag.weak("${input.shop}-${input.language}-${catalogue.revision}")
                CacheMetadata(Validators(tag), lifetime, vary)
            }) { input ->
                eager.transaction(input) { row -> row.render() }
            }
        )
        for (make in listOf(::scoped, ::negotiated)) {
            val store = Store()
            val read = direct.conditionalClient(HttpClient(routes(make(store))))
            assertIs<Conditional.NotModified>(either { read(shop, exists) }.getOrNull())
            assertEquals(0, store.renders)
            assertIs<Conditional.Found<Catalogue>>(either { read(shop, Conditions()) }.getOrNull())
            assertEquals(1, store.renders)
            assertEquals(2, store.closed)
        }
        val read = direct.conditionalClient(HttpClient(routes(adapter)))
        assertIs<Conditional.NotModified>(either { read(shop, exists) }.getOrNull())
        assertEquals(1, eager.renders)
        assertEquals(1, eager.closed)
        val english = assertIs<Conditional.Found<Catalogue>>(either { read(shop, Conditions()) }.getOrNull())
        val fr = Selection("flowers", "fr")
        val check = Conditions.revalidate(english.metadata.validators)
        val french = assertIs<Conditional.Found<Catalogue>>(either { read(fr, check) }.getOrNull())
        assertEquals("tulipe", french.value.product)
        assertEquals(vary, french.metadata.vary)
        assertNotEquals(english.metadata.validators.tag, french.metadata.validators.tag)
    }

    @Test
    fun `a deferred callback fails outside the snapshot even when the hit worked`() = runTest {
        val store = Store()
        val late = catalogue.deferred(Failure.Unacceptable) { input ->
            store.transaction(input) { row -> Representation(row.etag, lifetime, vary) { row.render() } }
        }
        val read = direct.conditionalClient(HttpClient(routes(late)))
        assertIs<Conditional.NotModified>(either { read(shop, exists) }.getOrNull())
        val failure = assertFailsWith<IllegalStateException> { either { read(shop, Conditions()) } }
        assertEquals("The read transaction is closed", failure.message)
    }

    @Test
    fun `coding selection precedes validation and follows lookup`() = runTest {
        val store = Store().apply { strong = true }
        val app = routes(negotiated(store))
        val refused: Headers = ["Accept-Encoding" to "*;q=0", "If-None-Match" to "*"]
        val request = Request(Method.GET, ["catalogues", "flowers"])
        assertEquals(Status.NotFound, app(request.copy(path = ["catalogues", "missing"], headers = refused)).status)
        assertEquals(Status.NotAcceptable, app(request.copy(headers = refused)).status)
        assertEquals(0, store.renders)
        val tag = assertNotNull(app(request).headers["ETag"])
        val gzip = "Accept-Encoding" to "gzip"
        val coded = app(request.copy(headers = [gzip, "If-None-Match" to tag]))
        assertEquals(Status.Ok, coded.status)
        assertNull(coded.headers["ETag"])
        assertEquals("gzip", coded.headers["Content-Encoding"])
        val hit = app(request.copy(headers = [gzip, "If-None-Match" to "*"]))
        assertEquals(Status.NotModified, hit.status)
        assertEquals(coded.headers.all("Vary"), hit.headers.all("Vary"))
        assertEquals(2, store.renders)
    }
}
