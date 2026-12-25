package tickets

import arrow.core.raise.either
import http.*
import http.Method.*
import kotlin.test.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest

class ApiTest {
    @Test
    fun `a generated client and an unbound endpoint use the same contract`() = runTest {
        val ticket = Ticket(1, 2, 5000L, true)
        val http = HttpClient(routes(
            Office.manifest.server { flowOf(ticket) },
            Office.reserve.server { raise(Refusal.SoldOut) },
        ))
        val client = Office.client(http)
        assertEquals([ticket], client.manifest { it.toList() })
        val order = Order(2, 1)
        val refused = either { client.reserve(order) }
        assertEquals(Refusal.SoldOut, refused.leftOrNull())
        context(http) {
            assertEquals(refused, either { Office.reserve(order) })
            assertEquals([ticket], Office.manifest { it.toList() })
        }
    }

    @Test
    fun `a secured stream binds a supplier and reads it on each call`() = runTest {
        val users = Authentication(staffToken, unauthenticated = { "Please sign in" }) { credential -> credential }
        val http = HttpClient(routes(
            Staff.lookup.server(users) { _, key -> Ticket(key, 1, 2500L, true) },
            Staff.manifest.server(users) { token ->
                flowOf(Ticket(token.toInt(), 1, 2500L, true))
            },
        ))
        assertFailsWith<IllegalStateException> { either { Staff.client(http).manifest { it.single() } } }
        var issued = 0
        val staff = Staff.client(http.with(staffToken) { (++issued).toString() })
        assertEquals(0, issued)
        repeat(2) { index ->
            val ticket = either { staff.manifest { it.single() } }.getOrNull()!!
            assertEquals(index + 1, ticket.key)
        }
        assertEquals(7, either { staff.lookup(7) }.getOrNull()?.key)
        assertEquals(3, issued)
    }

    @Test
    fun `method syntax keeps capture order and accepts a custom method`() {
        val search = GET("shows" / Path.int("id"), ok(text())) { id -> Parts.Pair(id, Query.string("q")) }
        val input = 7 to "live"
        assertEquals("/shows/7?q=live", search.encode(input).target())
        val purge = Method("PURGE")
        val expire: Endpoint<Unit, Nothing, String> = purge("cache", ok(text()))
        assertEquals(purge, expire.method)
    }
}
