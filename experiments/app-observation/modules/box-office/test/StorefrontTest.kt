package tickets

import arrow.core.raise.either
import http.*
import kotlin.test.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.decodeToString
import observation.*

class StorefrontTest {
    private val prices = Origin("https://prices.example")
    private val office = Origin("https://office.example")

    @Test
    fun `two upstreams share the incoming trace and keep their own origin`() = runTest {
        val readingPrice = CompletableDeferred<Unit>()
        val readingSeats = CompletableDeferred<Unit>()
        val pricing = routes(Prices.quote.server {
            readingPrice.complete(Unit)
            readingSeats.await()
            2500
        })
        val reservations = routes(
            Office.available.server {
                readingSeats.complete(Unit)
                readingPrice.await()
                8
            },
            Office.reserve.server { order -> Ticket(order.key, order.seats, 5000, false) },
            Office.confirm.server { key -> Ticket(key, 2, 5000, true) },
        )
        val trace = preview(prices, office).record(upstream = upstreams(prices to pricing, office to reservations)) {
            val listing = either { show() }.getOrNull()!!.bytes.decodeToString()
            assertContains(listing, "8 available")
            assertContains(listing, "€25.00")
            val receipt = either { book(2) }.getOrNull()!!.bytes.decodeToString()
            assertContains(receipt, "Booking confirmed")
            assertContains(receipt, "€50.00")
        }
        val page = trace.server(show).single().id
        assertEquals(page, trace.client(Prices.quote).single().parent)
        assertEquals(page, trace.client(Office.available).single().parent)
        val checkout = trace.server(book).single().id
        assertEquals(checkout, trace.client(Office.reserve).single().parent)
        assertEquals(checkout, trace.client(Office.confirm).single().parent)
    }

    @Test
    fun `origin mismatches fail before dispatch`() = runTest {
        val client = HttpClient { fail("Unexpected network call") }.at(prices)
        assertFailsWith<IllegalArgumentException> { client(Request(Method.GET, [], origin = office)) }
        val stub = routes(Prices.quote.server { 2500 })
        assertFailsWith<IllegalArgumentException> { upstreams(prices to stub, prices to stub) }
        assertFailsWith<IllegalStateException> { upstreams(prices to stub)(Request(Method.GET, [], origin = office)) }
    }
}
