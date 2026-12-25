package tickets

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either
import http.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest

context(_: Raise<BookingFailure>)
private suspend fun book(client: StaffClient, seats: Int): Ticket =
    client.session(onAccess = { raise(SignInRequired) }) { staff ->
        val held = staff.lookup(7)
        staff.confirm(held.key to Order(seats))
    }

class SessionTest {
    private val users = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
        if (token != "valid") raise(Unauthorized)
        token
    }
    private val server = routes(
        Staff.lookup.server(users) { _, key -> Ticket(key) },
        Staff.confirm.server(users) { _, [key, order] ->
            if (order.seats < 1) raise(Refusal.Expired)
            Ticket(key)
        },
    )

    @Test
    fun `a flat application error covers either stage of a booking`() = runTest {
        val valid = Staff.client(HttpClient(server).with(bearer) { "valid" })
        val invalid = Staff.client(HttpClient(server).with(bearer) { "invalid" })
        val good = either { book(valid, 1) }
        val denied = either { book(invalid, 1) }
        val refused = either { book(valid, 0) }
        assertEquals(Either.Right(Ticket(7)), good)
        assertEquals(Either.Left(SignInRequired), denied)
        assertEquals(Either.Left(Refusal.Expired), refused)
    }

    @Test
    fun `a session handles a credential rejected halfway through a workflow once`() = runTest {
        var calls = 0
        var redirects = 0
        val client = Staff.client(HttpClient(server).with(bearer) { if (++calls == 1) "valid" else "invalid" })
        val result: Either<Refusal, String> = either {
            client.session(onAccess = {
                redirects++
                "login"
            }) { staff ->
                val lookup: suspend (Int) -> Ticket = staff.lookup
                val confirm: suspend Raise<Refusal>.(Pair<Int, Order>) -> Ticket = staff.confirm
                confirm(lookup(7).key to Order(1))
                fail("continued after losing access")
            }
        }
        assertEquals(Either.Right("login"), result)
        assertEquals(2, calls)
        assertEquals(1, redirects)
    }

    @Test
    fun `literal paths stay independent from IDs`() {
        val a = Endpoint.get("health").returns(ok(text()))
        assertNull(a.documentation.id)
        assertEquals("/health", a.encode(Unit).target())
        assertEquals("/health", health.encode(Unit).target())
        assertEquals("ping", health.documentation.id)
        assertEquals("/create", authenticated.post("create").returns(noContent()).encode(Unit, "valid").target())
    }
}
