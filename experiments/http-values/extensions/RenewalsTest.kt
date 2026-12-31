package renewals

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.either
import arrow.core.raise.recover
import arrow.core.raise.withError
import http.*
import http.openapi.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import planned.Common
import planned.HoldFailure
import planned.Rejected
import tickets.*

private val customers = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
    if (token != "valid") raise(Unauthorized)
    "clerk"
}

context(_: Raise<Shared>)
private fun findHold(key: Int): Ticket = when (key) {
    0 -> raise(Missing(0))
    1 -> raise(Limited(30))
    else -> Ticket(key)
}

context(_: Raise<Common>)
private fun findPlanned(key: Int): Ticket = when (key) {
    0 -> raise(planned.Missing(0))
    1 -> raise(planned.Limited(30))
    else -> Ticket(key)
}

context(_: Raise<Unauthorized>, _: Raise<Shared>, _: Raise<TooLate>)
private suspend fun extend(orders: OrdersClient, renewals: RenewalsClient, key: Int): Ticket =
    renewals.split(orders.lookup(key).key)

context(_: Raise<Unauthorized>, errors: Raise<RenewalFailure>)
private suspend fun extendWrapped(orders: OrdersClient, renewals: RenewalsClient, key: Int): Ticket {
    val hold = errors.withError(::Lookup) { orders.lookup(key) }
    return renewals.wrapped(hold.key)
}

context(_: Raise<Unauthorized>, _: Raise<Shared>, _: Raise<TooLate>, _: Raise<Locked>)
private suspend fun update(
    orders: OrdersClient, renewals: RenewalsClient, transfers: TransfersClient, key: Int, move: Boolean,
): Ticket {
    val hold = orders.lookup(key)
    return if (move) transfers.transfer(hold.key) else renewals.split(hold.key)
}

// The inner builder can satisfy all three contexts if left unconstrained.
context(_: Raise<Unauthorized>, _: Raise<Shared>)
private suspend fun inferred(client: RenewalsClient, key: Int) = either { client.split(key) }

context(_: Raise<Unauthorized>, _: Raise<Shared>)
private suspend fun localOnly(client: RenewalsClient, key: Int): Either<TooLate, Ticket> =
    either { client.split(key) }

class RenewalsTest {
    private val serve = routes(
        Orders.lookup.server(customers) { _, key -> findHold(key) },
        Renewals.split.server(customers) { _, key ->
            val hold = findHold(key)
            if (key == 2) raise(TooLate)
            hold
        },
        Renewals.wrapped.server(customers) { _, key ->
            val hold = withError(::Lookup) { findHold(key) }
            if (key == 2) raise(TooLate)
            hold
        },
        Transfers.transfer.server(customers) { _, key ->
            if (key == 1) raise(Limited(30))
            if (key == 2) raise(Locked)
            findHold(key)
        },
        Renewals.planned.server(customers) { _, key ->
            val hold = findPlanned(key)
            if (key == 2) raise(Rejected(TooLate))
            hold
        },
    )
    private val http = HttpClient(serve).with(bearer) { "valid" }
    private val client = Renewals.client(http)

    @Test
    fun `split failures can be recovered independently`() = runTest {
        val renew: suspend context(Raise<Unauthorized>, Raise<Shared>, Raise<TooLate>) (Int) -> Ticket =
            client.split
        suspend fun submit(key: Int): Either<Shared, Ticket> = either {
            recover({
                recover({ renew(key) }) { _: TooLate -> Ticket(42) }
            }) { _: Unauthorized -> fail("access") }
        }
        assertEquals(Either.Left(Missing(0)), submit(0))
        assertEquals(Either.Left(Limited(30)), submit(1))
        assertEquals(Either.Right(Ticket(42)), submit(2))
        assertEquals(Either.Right(Ticket(3)), submit(3))
        val denied = Renewals.client(HttpClient(serve).with(bearer) { "invalid" })
        val result: Either<Unauthorized, Ticket> = either {
            recover({
                recover({ denied.split(2) }) { _: TooLate -> fail("local") }
            }) { _: Shared -> fail("shared") }
        }
        assertEquals(Either.Left(Unauthorized), result)
    }

    @Test
    fun `one local wrapper handles an entire imported family`() = runTest {
        suspend fun submit(key: Int): Either<RenewalFailure, Ticket> = either {
            recover({ client.wrapped(key) }) { _: Unauthorized -> fail("access") }
        }
        assertEquals(Either.Left(Lookup(Missing(0))), submit(0))
        assertEquals(Either.Left(Lookup(Limited(30))), submit(1))
        assertEquals(Either.Left(TooLate), submit(2))
        assertEquals(Either.Right(Ticket(3)), submit(3))
    }

    @Test
    fun `planned extension keeps common errors as original values`() = runTest {
        suspend fun submit(key: Int): Either<HoldFailure<TooLate>, Ticket> = either {
            recover({ client.planned(key) }) { _: Unauthorized -> fail("access") }
        }
        assertEquals(Either.Left(planned.Missing(0)), submit(0))
        assertEquals(Either.Left(planned.Limited(30)), submit(1))
        assertEquals(Either.Left(Rejected(TooLate)), submit(2))
        assertEquals(Either.Right(Ticket(3)), submit(3))
    }

    @Test
    fun `all representations use the same HTTP messages and OpenAPI cases`() = runTest {
        for (key in 0..3) {
            val a = serve(Renewals.split.encode(key, "valid"))
            val b = serve(Renewals.wrapped.encode(key, "valid"))
            val c = serve(Renewals.planned.encode(key, "valid"))
            assertEquals(listOf(404, 429, 409, 200)[key], a.status.code)
            if (key == 1) assertEquals("30", a.headers["Retry-After"])
            for (other in listOf(b, c)) {
                assertEquals(a.status, other.status)
                assertEquals(a.body, other.body)
                assertEquals(a.headers, other.headers)
            }
        }
        val paths = openApi(ApiInfo("Renewals", "1"), Renewals.operations).getValue("paths").jsonObject
        for (id in listOf("split", "wrapped", "planned")) {
            val operation = paths.getValue("/$id/{key}").jsonObject.getValue("post").jsonObject
            assertEquals(id, operation.getValue("operationId").jsonPrimitive.content)
            assertEquals(setOf("200", "400", "401", "404", "409", "429"), operation.getValue("responses").jsonObject.keys)
        }
    }

    @Test
    fun `lookup then renewal can be mapped once at the workflow boundary`() = runTest {
        val orders = Orders.client(http)
        suspend fun submit(key: Int): Either<RenewalFailure, Ticket> = either {
            withError(::Lookup) {
                recover({ extend(orders, client, key) }) { _: Unauthorized -> fail("access") }
            }
        }
        suspend fun wrapped(key: Int): Either<RenewalFailure, Ticket> = either {
            recover({ extendWrapped(orders, client, key) }) { _: Unauthorized -> fail("access") }
        }
        for (key in 0..3) assertEquals(wrapped(key), submit(key))
        assertEquals(Either.Left(Lookup(Missing(0))), submit(0))
        assertEquals(Either.Left(TooLate), submit(2))
    }

    @Test
    fun `two independent operations share one lookup context`() = runTest {
        val orders = Orders.client(http)
        val transfers = Transfers.client(http)
        suspend fun submit(key: Int, move: Boolean): Either<Shared, Ticket> = either {
            recover({
                recover({
                    recover({ update(orders, client, transfers, key, move) }) { _: Locked -> Ticket(-1) }
                }) { _: TooLate -> Ticket(-2) }
            }) { _: Unauthorized -> fail("access") }
        }
        assertEquals(Either.Left(Missing(0)), submit(0, false))
        assertEquals(Either.Right(Ticket(-1)), submit(2, true))
        assertEquals(Either.Right(Ticket(-2)), submit(2, false))
        assertEquals(Either.Right(Ticket(3)), submit(3, true))
    }

    @Test
    fun `a generated constructor accepts the adapted family`() {
        val generated = Cases.RenewalFailure(
            lookup = shared.transform(::Lookup, Lookup::reason),
            tooLate = case(Status.Conflict),
        )
        for (error in listOf(Lookup(Missing(0)), Lookup(Limited(30)), TooLate)) {
            val a = renewal.response(error)
            val b = generated.response(error)
            assertEquals(a.status, b.status)
            assertEquals(a.headers, b.headers)
            assertEquals(a.body, b.body)
        }
    }

    @Test
    fun `explicit result type keeps outer handlers active`() = runTest {
        suspend fun submit(key: Int, precise: Boolean): Either<Shared, Either<Any, Ticket>> = either {
            recover({
                if (precise) localOnly(client, key) else inferred(client, key)
            }) { _: Unauthorized -> fail("access") }
        }
        assertEquals(Either.Right(Either.Left(Missing(0))), submit(0, precise = false))
        assertEquals(Either.Left(Missing(0)), submit(0, precise = true))
        assertEquals(Either.Right(Either.Left(TooLate)), submit(2, precise = true))
    }

    @Test
    fun `same status across two outputs is rejected`() {
        assertFailsWith<IllegalStateException> {
            authenticated.get("bad").errors(shared, case(Status.NotFound)).returns(noContent())
        }
    }
}
