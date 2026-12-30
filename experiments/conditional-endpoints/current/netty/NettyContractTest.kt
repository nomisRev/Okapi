package current.netty

import arrow.core.raise.either
import arrow.fx.coroutines.resourceScope
import current.contract.*
import fixed.Rename
import fixed.RequiredMatch
import http.*
import http.cache.*
import http.netty.nettyClient
import http.netty.nettyServer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import products.NewProduct
import products.Product

class NettyContractTest {
    @Test
    fun aMissingConditionKeepsTheCachedProductAndAValidRetryInvalidatesIt() = runBlocking {
        resourceScope {
            val id: Long = 1
            val lock = Mutex()
            val reads = AtomicInteger()
            val writes = AtomicInteger()
            val attempts = AtomicInteger()
            var product = Product(id, "Keyboard", 1)
            fun tag() = EntityTag.strong("v" + product.version)
            val put = requiredRoute { key, name, accepts ->
                lock.withLock {
                    writes.incrementAndGet()
                    if (key != id || !accepts(Validators(tag()))) null
                    else product.copy(name = name, version = product.version + 1).also { product = it }
                }
            }
            val change = routes(put)
            val app: HttpHandler = { request ->
                if (request.method == Method.GET) lock.withLock {
                    reads.incrementAndGet()
                    Response(Status.Ok, ["Cache-Control" to "max-age=60", "ETag" to tag().toString()], Content(product.name))
                } else {
                    attempts.incrementAndGet()
                    change(request)
                }
            }
            val server = nettyServer(app, host = "127.0.0.1")
            val http = nettyClient("http://127.0.0.1:${server.port}").with(cache())
            val get = Request(Method.GET, ["products", "1"])
            val original = http(get)
            val version = assertNotNull(EntityTag.parse(assertNotNull(original.headers["ETag"])))
            val edit = Rename(id, RequiredMatch(version), NewProduct("Split keyboard"))

            // A typed caller supplies the field. Simulate an intermediary dropping it on the wire.
            val dropMatch: Middleware = { next -> { request ->
                next(request.copy(headers = request.headers.without("If-Match")))
            } }
            val stripped = http.with(dropMatch)
            repeat(2) {
                val failure = required.exchange(stripped, edit) { response ->
                    either<Any, Product> { response.decode() }.leftOrNull()
                }
                val explanation = assertIs<MatchRequired>(failure).message
                assertContains(explanation, "ETag")
                assertContains(explanation, "If-Match")
            }
            // RFC 6585, 3. Neither 428 was reused. The handler never received either PUT.
            assertEquals(2, attempts.get())
            assertEquals(0, writes.get())
            assertEquals("Keyboard", http(get).body.decodeToString())
            assertEquals(1, reads.get())

            val save = required.client(http)
            assertEquals(Product(id, "Split keyboard", 2), either<Any, Product> { save(edit) }.getOrNull())
            assertEquals("Split keyboard", http(get).body.decodeToString())
            assertEquals(2, reads.get())
            assertEquals(Status.PreconditionFailed, either<Any, Product> { save(edit) }.leftOrNull())
            assertEquals("Split keyboard", http(get).body.decodeToString())
            assertEquals(2, reads.get())
            assertEquals(2, writes.get())
        }
    }
}
