package products

import arrow.core.raise.either
import arrow.fx.coroutines.resourceScope
import http.*
import http.cache.*
import http.cache.experiment.direct.conditionalClient
import http.netty.nettyClient
import http.netty.nettyServer
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*

class ProductTest {
    private val id: Long = 1

    private fun live(test: suspend (Database, HttpClient, Collection<Int>) -> Unit) = runBlocking {
        Database.open { db ->
            resourceScope {
                val statuses = ConcurrentLinkedQueue<Int>()
                val app = routes(readRoute(db), renameRoute(db))
                val trace: HttpHandler = { request ->
                    app(request).also { response ->
                        statuses.add(response.status.code)
                        if (response.status == Status.NotModified) assertSame(Content.Empty, response.body)
                    }
                }
                val server = nettyServer(trace, host = "127.0.0.1")
                val http = nettyClient("http://127.0.0.1:${server.port}")
                test(db, http, statuses)
            }
        }
    }

    @Test
    fun slides() = live { db, http, statuses ->
        val read = getProduct.conditionalClient(http)
        val rename = renameProduct.client(http)
        val first = assertIs<Conditional.Found<Product>>(either { read(id, Conditions()) }.getOrNull())
        assertEquals(Product(id, "Keyboard", 1), first.value)
        assertEquals(60.seconds, first.metadata.control.maxAge)
        val v1 = assertNotNull(first.metadata.validators.tag).toString()
        assertEquals("\"v1\"", v1)
        val check = Conditions.revalidate(first.metadata.validators)
        val hit = assertIs<Conditional.NotModified>(either { read(id, check) }.getOrNull())
        assertEquals(first.metadata.validators, hit.metadata.validators)
        assertEquals(2, db.queries.get())
        assertEquals(listOf(200, 304), statuses.toList())

        val request = Rename(id, v1, NewProduct("Mechanical keyboard"))
        val updated = Product(id, "Mechanical keyboard", 2)
        assertEquals(updated, either { rename(request) }.getOrNull())
        val stale = request.copy(body = NewProduct("Split keyboard"))
        assertEquals(RenameError.Mismatch, either { rename(stale) }.leftOrNull())
        assertEquals(updated, db.find(id))
        val current = assertIs<Conditional.Found<Product>>(either { read(id, check) }.getOrNull())
        val v2 = assertNotNull(current.metadata.validators.tag).toString()
        assertEquals("\"v2\"", v2)
        val result = either { rename(stale.copy(ifMatch = v2)) }.getOrNull()
        assertEquals(Product(id, "Split keyboard", 3), result)
        assertEquals(result, db.find(id))
        assertEquals(listOf(200, 304, 200, 412, 200, 200), statuses.toList())
    }

    @Test
    fun rejectedWrites() = live { db, http, statuses ->
        val rename = renameProduct.client(http)
        val request = Rename(id, null, NewProduct("Split keyboard"))
        assertEquals(RenameError.Required, either { rename(request) }.leftOrNull())
        assertEquals(RenameError.Invalid, either { rename(request.copy(ifMatch = "v1")) }.leftOrNull())
        for (tag in ["W/\"v1\"", "\"v01\""]) {
            assertEquals(RenameError.Mismatch, either { rename(request.copy(ifMatch = tag)) }.leftOrNull())
        }
        val read = getProduct.conditionalClient(http)
        val missing: Long = 2
        assertEquals(Missing, either { read(missing, Conditions(ifNoneMatch = EntityTags.Any)) }.leftOrNull())
        assertEquals(listOf(428, 400, 412, 412, 404), statuses.toList())
        assertEquals(Product(id, "Keyboard", 1), db.find(id))
    }

    @Test
    fun twoWriters() = live { db, http, statuses ->
        val rename = renameProduct.client(http)
        val results = coroutineScope {
            listOf("Left", "Right").map { name ->
                async { either { rename(Rename(id, "\"v1\"", NewProduct(name))) } }
            }.awaitAll()
        }
        assertEquals(listOf(200, 412), statuses.sorted())
        assertEquals(RenameError.Mismatch, results.mapNotNull { it.leftOrNull() }.single())
        val winner = results.mapNotNull { it.getOrNull() }.single()
        assertEquals(2, winner.version)
        assertEquals(winner, db.find(id))
    }
}
