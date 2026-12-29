package flowers

import arrow.core.raise.either
import arrow.core.raise.recover
import arrow.fx.coroutines.resourceScope
import comparison.Catalogue
import comparison.Failure
import comparison.Selection
import http.*
import http.cache.*
import http.cache.experiment.ReadRequest
import http.cache.experiment.direct.*
import http.netty.nettyClient
import http.netty.nettyServer
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class FlowerShopTest {
    @Test
    fun journey() = runBlocking {
        for (make in listOf(::negotiated, ::shorthand, ::identity)) Flowers.open { db ->
            resourceScope {
                val clock = ShopClock()
                val visit = Visit(db)
                val route = make(db, clock)
                assertSame(catalogue, route.operation)
                val server = nettyServer(visit.trace(routes(route)), host = "127.0.0.1")
                val http = nettyClient("http://127.0.0.1:${server.port}")
                val reader = Reader(http, clock)
                println("GET /catalogues/flowers via ${make.name}")
                browse(reader, db, clock, visit)
            }
        }
    }

    private suspend fun browse(reader: Reader, db: Flowers, clock: ShopClock, visit: Visit) {
        val (read, inspect, validate) = reader
        val shop = Selection("flowers")
        val tulip = Catalogue("flowers", "tulip", 1)
        val rose = Catalogue("flowers", "rose", 2)
        val v1 = "W/\"flowers-en-1\""
        val v2 = "W/\"flowers-en-2\""
        recover({
            val first = inspect(ReadRequest(shop))
            assertIs<Conditional.Found<Catalogue>>(first)
            assertEquals(tulip, first.value)
            val validators = first.metadata.validators
            val condition = Conditions.revalidate(validators)
            visit.expect("1  Open the shop", 200, tag = v1)

            assertEquals(tulip, read(shop))
            visit.expect("2  Fresh entry", null)

            clock.expire()
            assertEquals(tulip, read(shop))
            visit.expect("3  Revalidate", 304, "If-None-Match $v1", v1)

            val same = validate(shop, condition)
            assertIs<Conditional.NotModified>(same)
            assertEquals(validators, same.metadata.validators)
            visit.expect("4  Explicit check", 304, "If-None-Match $v1", v1)

            db.publishRose()
            assertEquals(tulip, read(shop))
            visit.expect("5  Update during freshness", null)

            val changed = validate(shop, condition)
            assertIs<Conditional.Found<Catalogue>>(changed)
            assertEquals(rose, changed.value)
            visit.expect("6  Explicit update", 200, "If-None-Match $v1", v2)

            assertEquals(tulip, read(shop))
            visit.expect("7  The cache still holds v1", null)

            // Ask the cache to check its own tag. Supplying an application tag bypassed it above.
            val refresh = Conditions(control = CacheControl.NoCache)
            val replaced = validate(shop, refresh)
            assertIs<Conditional.Found<Catalogue>>(replaced)
            assertEquals(rose, replaced.value)
            visit.expect("8a Refresh through the cache", 200, "If-None-Match $v1", v2)

            val confirmed = validate(shop, refresh)
            assertIs<Conditional.Found<Catalogue>>(confirmed)
            assertEquals(rose, confirmed.value)
            visit.expect("8b Refresh again", 304, "If-None-Match $v2", v2)

            assertEquals(rose, read(shop))
            visit.expect("8c Read the replacement", null)

            // RFC 9110, 13.1.1. Even the current weak tag fails the strong comparison.
            val current = assertNotNull(changed.metadata.validators.tag)
            val match = Conditions(ifMatch = EntityTags(current))
            assertEquals(Conditional.PreconditionFailed, validate(shop, match))
            visit.expect("9  Weak If-Match", 412, "If-Match $v2")

            val french = Selection("flowers", "fr")
            assertEquals(Catalogue("flowers", "tulipe", 1), read(french))
            visit.expect("10 French variant", 200, tag = "W/\"flowers-fr-1\"")
        }) { problem: Failure -> fail("Unexpected $problem") }

        val exists = Conditions(ifNoneMatch = EntityTags.Any)
        val missing = either { validate(Selection("missing"), exists) }
        assertEquals(Failure.Missing, missing.leftOrNull())
        visit.expect("11 Missing shop", 404, "If-None-Match *")
    }

    @Test
    fun negotiation() = runBlocking {
        for (make in listOf(::negotiated, ::shorthand)) Flowers.open { db ->
            resourceScope {
                val clock = ShopClock()
                val visit = Visit(db)
                val server = nettyServer(visit.trace(routes(make(db, clock))), host = "127.0.0.1")
                val http = nettyClient("http://127.0.0.1:${server.port}")
                val refuse: Middleware = { next ->
                    { request -> next(request.copy(headers = request.headers + ("Accept-Encoding" to "*;q=0"))) }
                }
                val validate = Reader(http.with(refuse), clock).validate
                val exists = Conditions(ifNoneMatch = EntityTags.Any)
                val result = either { validate(Selection("flowers"), exists) }
                assertEquals(Failure.Unacceptable, result.leftOrNull())
                visit.expect("12 Refuse all codings", 406, "If-None-Match *")
            }
        }
    }
}
