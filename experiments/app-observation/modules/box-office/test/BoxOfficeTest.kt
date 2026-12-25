package tickets

import arrow.core.raise.either
import http.*
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import observation.*

private val prices = routes(Prices.quote.server { 2500 })

class BoxOfficeTest {
    @Test
    fun `competing orders can both quote but only one gets the last seat`() = runTest {
        val both = CompletableDeferred<Unit>()
        var quotes = 0
        val upstream = routes(Prices.quote.server {
            if (++quotes == 2) both.complete(Unit)
            both.await()
            2500
        })
        val trace = performance(1).record(upstream = upstream) {
            val attempts = coroutineScope {
                (1..2).map { key -> async { either { Office.reserve(Order(key, 1)) } } }.awaitAll()
            }
            assertEquals(1, attempts.count { it.isRight() })
            assertEquals(Refusal.SoldOut, attempts.mapNotNull { it.leftOrNull() }.single())
            assertEquals(0, Office.available())
        }
        assertEquals(2, trace.client(Prices.quote).size)
        assertEquals(1, trace.spans(reserveSeats).count { it.raised(Refusal::class) })
        assertEquals([200, 409], trace.server(Office.reserve).map { it.status!!.code }.sorted())
    }

    @Test
    fun `a racing retry reuses the winning price and cannot consume more stock`() = runTest {
        val first = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        var quotes = 0
        val upstream = routes(Prices.quote.server {
            if (++quotes == 1) {
                first.complete(Unit)
                resume.await()
                3000
            } else 2500
        })
        val order = Order(7, 1)
        performance(2).test(upstream = upstream) {
            coroutineScope {
                val slow = async { either { Office.reserve(order) } }
                first.await()
                val retry = either { Office.reserve(order) }
                resume.complete(Unit)
                assertEquals(Ticket(7, 1, 2500L, false), retry.getOrNull())
                assertEquals(retry, slow.await())
                assertEquals(retry, either { Office.reserve(order) })
            }
            assertEquals(Refusal.ReusedKey, either { Office.reserve(Order(7, 2)) }.leftOrNull())
            assertEquals(Refusal.InvalidQuantity, either { Office.reserve(Order(8, 0)) }.leftOrNull())
            assertEquals(2, quotes)
            assertEquals(1, Office.available())
        }
    }

    @Test
    fun `the deadline frees a hold without losing confirmed tickets`() = runTest {
        var time = Instant.parse("2026-03-04T12:00:00Z")
        val clock = object : Clock { override fun now() = time }
        performance(3).test(clock = clock, upstream = prices) {
            either { Office.reserve(Order(1, 2)) }.getOrNull()!!
            either { Office.reserve(Order(2, 1)) }.getOrNull()!!
            val sold = either { Office.confirm(2) }.getOrNull()!!
            assertEquals(0, Office.available())
            time += 5.minutes
            assertEquals(2, Office.available())
            assertEquals(Refusal.Expired, either { Office.confirm(1) }.leftOrNull())
            assertEquals(Refusal.Expired, either { Office.reserve(Order(1, 2)) }.leftOrNull())
            assertEquals(sold, either { Office.confirm(2) }.getOrNull())
            assertEquals([sold], Office.manifest { it.toList() })
        }
    }

    @Test
    fun `a cancelled or refused quote leaves the key free for a retry`() = runTest {
        val entered = CompletableDeferred<Unit>()
        var calls = 0
        val upstream = routes(Prices.quote.server {
            when (++calls) {
                1 -> { entered.complete(Unit); awaitCancellation() }
                2 -> raise("sale closed")
                else -> 2500
            }
        })
        val order = Order(9, 1)
        val trace = performance(1).record(upstream = upstream) {
            coroutineScope {
                val request = async { either { Office.reserve(order) } }
                entered.await()
                request.cancelAndJoin()
            }
            assertEquals(Refusal.Closed, either { Office.reserve(order) }.leftOrNull())
            assertEquals(1, Office.available())
            assertTrue(either { Office.reserve(order) }.isRight())
        }
        val callsToPrices = trace.client(Prices.quote)
        assertEquals(RecordedTrace.Completion.Cancelled, callsToPrices.first().completion)
        assertEquals(Status.NotFound, callsToPrices[1].status)
        assertEquals(Status.Conflict, trace.server(Office.reserve)[1].status)
    }

    @Test
    fun `a supplied inventory is shared while an application acquires its own on each start`() = runTest {
        val shared = boxOffice(Inventory(2, 5.minutes))
        shared.test(upstream = prices) { buyLastSeats() }
        shared.test(upstream = prices) { assertEquals(0, Office.available()) }
        val isolated = performance(2)
        repeat(2) { isolated.test(upstream = prices) { buyLastSeats() } }
    }
}
