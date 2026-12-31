package tickets

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.*

context(_: Access<Status.Unauthorized>, _: Raise<Status.NotFound>)
private suspend fun StockClient.tryReserve(key: Int, handled: MutableList<Status>): Unit =
    attempt(
        { reserve(key) },
        { gone: Status.Gone -> handled.add(gone); Unit },
        { conflict: Status.Conflict -> handled.add(conflict); Unit },
    )

class RecoveryTest {
    @Test
    fun `the caller selects two of three errors and access stays independent`() = runBlocking {
        var status: Status = Status.NoContent
        val client = Stock.client(HttpClient { Response(status) }).with(OfficeToken("Ada"))
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
        val reserve = Endpoint.secured(bearer).errors(Status.Unauthorized)
            .post { "try" / int("key") }.errors(Status.NotFound).returns(Status.NoContent)
        val handled = mutableListOf<Status>()
        val proxy = routes(reserve.server(auth) { _, key -> client.tryReserve(key, handled) })
        for (code in listOf(Status.NoContent, Status.NotFound, Status.Unauthorized, Status.Conflict, Status.Gone)) {
            status = code
            val result = proxy(reserve.encode(1, OfficeToken("Ada")))
            assertEquals(if (code == Status.Conflict || code == Status.Gone) Status.NoContent else code, result.status)
        }
        assertEquals(listOf<Status>(Status.Conflict, Status.Gone), handled)
    }
}

private typealias BuyerAccess = Access<Status.Unauthorized>

context(_: BuyerAccess, _: Raise<Missing>)
private suspend fun HoldsProbeClient.confirmOrRefresh(key: Int): String =
    attempt({ confirm(key); "confirmed" }, { _: Expired -> "refresh" })

// This adapter is safe to retain. The access scope is created on every invocation.
private enum class Booking { Confirmed, Refresh, MissingHold, SignIn }

private class Checkout(private val client: HoldsProbeClient) {
    private inline fun signedIn(block: context(BuyerAccess) () -> Booking): Booking =
        recoverAccess(block) { Booking.SignIn }

    suspend fun confirm(key: Int): Booking = signedIn {
        attempt(
            { client.confirm(key); Booking.Confirmed },
            { _: Expired -> Booking.Refresh },
            { _: Missing -> Booking.MissingHold },
        )
    }
}

private object Another

class DomainRecoveryTest {
    @Test
    fun `either domain error can be selected independently and in reverse order`() = runBlocking {
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
        val server = routes(HoldsProbe.confirm.server(auth) { _, key ->
            when (key) {
                1 -> raise(Missing)
                2 -> raise(Expired)
                else -> Unit
            }
        })
        val client = HoldsProbe.client(HttpClient(server)).with(OfficeToken("Ada"))
        val checkout = Checkout(client)
        assertEquals(Booking.Confirmed, checkout.confirm(0))
        assertEquals(Booking.MissingHold, checkout.confirm(1))
        assertEquals(Booking.Refresh, checkout.confirm(2))
        val denied = HoldsProbe.client(HttpClient { Response(Status.Unauthorized) }).with(OfficeToken("Ada"))
        assertEquals(Booking.SignIn, Checkout(denied).confirm(0))
        recoverAccess({
            for (key in 0..2) {
                val result = attempt({ client.confirmOrRefresh(key) }, { _: Missing -> "missing" })
                assertEquals(listOf("confirmed", "missing", "refresh")[key], result)
                val reverse = attempt(
                    { attempt({ client.confirm(key); "ok" }, { _: Missing -> "missing" }) },
                    { _: Expired -> "expired" },
                )
                assertEquals(listOf("ok", "missing", "expired")[key], reverse)
            }
        }, { _: Status.Unauthorized -> fail() })
    }

    @Test
    fun `explicit wide handler can consume every business failure`() = runBlocking {
        var status: Status = Status.NotFound
        val client = HoldsProbe.client(HttpClient { Response(status) }).with(OfficeToken("Ada"))
        for (code in listOf(Status.NotFound, Status.Conflict, Status.Unauthorized)) {
            status = code
            val result = recoverAccess({
                attempt({ client.confirm(1); "ok" }, { _: Any -> "business" })
            }, { _: Status.Unauthorized -> "denied" })
            assertEquals(if (code == Status.Unauthorized && !wrappedDenials) "denied" else "business", result)
        }
    }

    @Test
    fun `a handler can re-raise to the outside and never enters a sibling`() {
        val result: String = attempt({
            attempt(
                { raise(Expired) },
                { _: Missing -> fail("sibling") },
                { _: Expired -> raise(Missing) },
            )
        }, { _: Missing -> "outer" })
        assertEquals("outer", result)
    }

    @Test
    fun `exceptions and cancellation escape unchanged`() {
        for (cause in listOf(CancellationException("cancel"), IllegalStateException("boom"))) {
            assertSame(cause, assertFails {
                attempt({ throw cause }, { _: Missing -> fail() }, { _: Expired -> fail() })
            })
            assertSame(cause, assertFails {
                attempt({ raise(Expired) }, { _: Missing -> fail() }, { _: Expired -> throw cause })
            })
        }
    }

    @Test
    fun `nine independent contexts including the innermost and outermost`() {
        for (n in 0..9) {
            val result: Int = attempt({
                when (n) {
                    1 -> raise(Missing)
                    2 -> raise(Expired)
                    3 -> raise(Another)
                    4 -> raise(Status.Gone)
                    5 -> raise(Status.Conflict)
                    6 -> raise(Status.BadRequest)
                    7 -> raise(Status.NotFound)
                    8 -> raise(Status.Forbidden)
                    9 -> raise(CapacityReached)
                    else -> 0
                }
            }, { _: Missing -> 1 }, { _: Expired -> 2 }, { _: Another -> 3 },
               { _: Status.Gone -> 4 }, { _: Status.Conflict -> 5 }, { _: Status.BadRequest -> 6 },
               { _: Status.NotFound -> 7 }, { _: Status.Forbidden -> 8 }, { _: CapacityReached -> 9 })
            assertEquals(n, result)
        }
    }
}

class CollisionProbeTest {
    @Test
    fun `a single Unit context silently collapses both unlabelled outputs`() = runBlocking {
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
        val builder = Endpoint.secured(bearer).errors(Status.Unauthorized)
        val upstream = builder.post { "api" / int("key") }
            .peers(case(Status.NotFound), case(Status.Conflict)).returns(Status.NoContent)
        val downstream = builder.post { "proxy" / int("key") }
            .errors(case(Status.NotFound)).returns(Status.NoContent)
        val call = upstream.client(HttpClient { Response(Status.Conflict) }.with(bearer) { OfficeToken("Ada") })
        val proxy = routes(downstream.server(auth) { _, key -> call(key) })
        assertEquals(Status.NotFound, proxy(downstream.encode(1, OfficeToken("Ada"))).status)
    }
}
