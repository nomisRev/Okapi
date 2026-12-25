package tickets

import arrow.core.Either
import arrow.core.raise.either
import http.*
import http.Method.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest

class ValuesTest {
    @Test
    fun `every spelling can call the same server`() = runTest {
        val holds = OfficeV1.holds
        val client = HttpClient(routes(
            holds.reserve.server { order ->
                if (order.seats < 1) raise(Refusal.InvalidQuantity)
                Ticket(order.key, order.seats, 500L, false)
            },
            holds.confirm.server { key -> Ticket(key, 1, 500L, true) },
        ))

        suspend fun checkContract(reserve: Endpoint<Order, Refusal, Ticket>, confirm: Endpoint<Int, Refusal, Ticket>) {
            assertEquals("/v1/holds", reserve.encode(Order(7, 1)).target())
            assertEquals("/v1/holds/7/confirm", confirm.encode(7).target())
            context(client) {
                val held = either { reserve(Order(7, 1)) }
                val refused = either { reserve(Order(7, 0)) }
                val confirmed = either { confirm(7) }
                assertEquals(Either.Right(Ticket(7, 1, 500L, false)), held)
                assertEquals(Either.Left(Refusal.InvalidQuantity), refused)
                assertEquals(Either.Right(Ticket(7, 1, 500L, true)), confirmed)
            }
        }

        checkContract(BoxOffice.Holds.reserve, BoxOffice.Holds.confirm)
        checkContract(holds.reserve, holds.confirm)
        checkContract(Fluent.reserve, Fluent.confirm)
        checkContract(Catalogue.holds.reserve, Catalogue.holds.confirm)
        checkContract(Bookings.reserve, Bookings.confirm)
    }

    @Test
    fun `a parent capture participates in both inputs`() {
        val holds = VenueHolds("venues" / Path.string("venue") / "holds")
        val reserve: Endpoint<Pair<String, Order>, Refusal, Ticket> = holds.reserve
        val confirm: Endpoint<Pair<String, Int>, Refusal, Ticket> = holds.confirm
        assertEquals("/venues/main/holds", reserve.encode("main" to Order(7, 1)).target())
        assertEquals("/venues/main/holds/7/confirm", confirm.encode("main" to 7).target())
    }

    @Test
    fun `two mounts keep their own paths`() {
        val first = OfficeV1.holds
        val second = Holds("v2/bookings")
        assertEquals("/v2/bookings/7/confirm", second.confirm.encode(7).target())
        assertEquals("/v1/holds/7/confirm", first.confirm.encode(7).target())
        assertSame(first.confirm, first.operations.last())
    }

    @Test
    fun `delegation keeps the operations themselves`() {
        val entries = Catalogue.operations
        assertEquals(["holds.reserve", "holds.confirm", "lookup"], entries.keys.toList())
        assertSame(Catalogue.holds.reserve, entries["holds.reserve"])
        assertSame(Catalogue.lookup, entries["lookup"])
        assertEquals("/staff/{key}", Catalogue.lookup.path.toString())
    }

    @Test
    fun `fluent calls retain capture and result types`() {
        val available: Endpoint<Unit, Nothing, Int> = Fluent.available
        assertEquals("/v1/available", available.encode(Unit).target())
        val pair: Endpoint<Pair<Int, String>, Nothing, Int> =
            POST("holds" / Path.int("key")).input { key -> Parts.Pair(key, text()) }.returns(ok(json<Int>()))
        assertEquals("/holds/7", pair.encode(7 to "Ada").target())
    }
}
