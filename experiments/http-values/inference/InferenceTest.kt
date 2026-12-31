package renewals

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.context.either as contextEither
import arrow.core.raise.either
import arrow.core.raise.recover
import http.*
import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import tickets.*

private val customers = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
    if (token != "valid") raise(Unauthorized)
    "clerk"
}

context(errors: Raise<Shared>)
private fun hold(key: Int): Ticket = when (key) {
    0 -> errors.raise(Missing(0))
    1 -> errors.raise(Limited(30))
    else -> Ticket(key)
}

context(_: Raise<Unauthorized>, _: Raise<Shared>)
private suspend fun untyped(api: RenewalsClient, key: Int) = either { api.split(key) }

context(_: Raise<Unauthorized>, _: Raise<Shared>)
private suspend fun contextual(api: RenewalsClient, key: Int) = contextEither { api.split(key) }

context(_: Raise<Unauthorized>, _: Raise<Shared>)
private suspend fun typed(api: RenewalsClient, key: Int): Either<TooLate, Ticket> =
    either { api.split(key) }

context(_: Raise<Unauthorized>, _: Raise<Shared>)
private suspend fun fallback(api: RenewalsClient, key: Int): Ticket =
    recover({ api.split(key) }) { _: TooLate -> Ticket(42) }

context(_: Raise<Unauthorized>, _: Raise<Shared>)
private suspend fun selected(api: RenewalsClient, key: Int) = api.split.attempt(key)

context(_: Raise<Unauthorized>)
private suspend fun two(api: OrdersClient, key: Int) = api.lookup.attempt(key)

context(_: Raise<SignInRequired>)
private suspend fun widenedToParent(api: StaffClient<SignInRequired>) =
    either { api.confirm(2 to Order(1)) }

context(_: Raise<SignInRequired>)
private suspend fun selectedLocal(api: StaffClient<SignInRequired>) =
    api.confirm.attempt(2 to Order(1))

class InferenceTest {
    private val stop = CancellationException("stop")
    private val serve = routes(
        Renewals.split.server(customers) { _, key ->
            val ticket = hold(key)
            if (key == 2) arrow.core.raise.context.raise(TooLate)
            if (key == 4) throw stop
            ticket
        },
        Staff.confirm.server(customers) { _, _ -> raise(Refusal.Expired) },
        Orders.lookup.server(customers) { _, key -> hold(key) },
    )
    private val transport = HttpClient(serve).with(bearer) { "valid" }
    private val client = Renewals.client(transport)
    private val invalid = Renewals.client(HttpClient(serve).with(bearer) { "invalid" })

    private suspend fun <T> outer(block: suspend context(Raise<Unauthorized>, Raise<Shared>) () -> T):
        Either<Unauthorized, Either<Shared, T>> = either {
        val auth = this
        either { block(auth, this) }
    }

    @Test
    fun `both Arrow builders can capture outer failures`() = runTest {
        val caught = Either.Right(Either.Right(Either.Left(Missing(0))))
        assertEquals(caught, outer { untyped(client, 0) })
        assertEquals(caught, outer { contextual(client, 0) })
        val denied = Either.Right(Either.Right(Either.Left(Unauthorized)))
        assertEquals(denied, outer { untyped(invalid, 2) })
        assertEquals(denied, outer { contextual(invalid, 2) })
    }

    @Test
    fun `endpoint supplies the exact local result type`() = runTest {
        val call = client.split
        for (api in listOf(client, invalid)) {
            for (key in 0..3) {
                val expected = outer { typed(api, key) }
                val inferred = outer { selected(api, key) }
                val precise: Either<Unauthorized, Either<Shared, Either<TooLate, Ticket>>> = inferred
                assertEquals(expected, precise)
            }
        }
        assertEquals(Either.Left(Unauthorized), outer { invalid.split.attempt(2) })
        assertEquals(Either.Right(Either.Left(Missing(0))), outer { call.attempt(0) })
        assertEquals(Either.Right(Either.Left(Limited(30))), outer { call.attempt(1) })
        assertEquals(Either.Right(Either.Right(Either.Left(TooLate))), outer { call.attempt(2) })
        assertEquals(Either.Right(Either.Right(Either.Right(Ticket(3)))), outer { call.attempt(3) })
    }

    @Test
    fun `recover selects a failure by type without a result wrapper`() = runTest {
        assertEquals(Either.Left(Unauthorized), outer { fallback(invalid, 2) })
        assertEquals(Either.Right(Either.Left(Missing(0))), outer { fallback(client, 0) })
        assertEquals(Either.Right(Either.Right(Ticket(42))), outer { fallback(client, 2) })
        assertEquals(Either.Right(Either.Right(Ticket(3))), outer { fallback(client, 3) })
    }

    @Test
    fun `two context lookup also infers its declared error`() = runTest {
        val api = Orders.client(transport)
        val inferred = either { two(api, 0) }
        val precise: Either<Unauthorized, Either<Shared, Ticket>> = inferred
        assertEquals(Either.Right(Either.Left(Missing(0))), precise)
    }

    @Test
    fun `explicit forwarding separates identical Kotlin types`() = runTest {
        val endpoint = Endpoint.secured(bearer).errors(case(Status.Unauthorized, text()))
            .get { "test" / int("key") }.errors(case(Status.Conflict, text())).returns(ok(text()))
        val auth = Authentication(bearer, unauthenticated = { "missing" }) { token ->
            if (token != "valid") raise("access")
            "clerk"
        }
        val server = routes(endpoint.server(auth) { _, _ -> raise("business") })
        suspend fun submit(token: String): Either<String, Either<String, String>> {
            val call = endpoint.client(HttpClient(server).with(bearer) { token })
            return either { call.attempt(7) }
        }
        assertEquals(Either.Left("access"), submit("invalid"))
        assertEquals(Either.Right(Either.Left("business")), submit("valid"))
    }

    @Test
    fun `a common parent can shadow an outer context without Any`() = runTest {
        val unauthenticated = Staff.client(HttpClient(serve).with(bearer) { "invalid" }) { SignInRequired }
        val wide = either { widenedToParent(unauthenticated) }
        val precise: Either<SignInRequired, Either<BookingFailure, Ticket>> = wide
        assertEquals(Either.Right(Either.Left(SignInRequired)), precise)
        val local = either { selectedLocal(unauthenticated) }
        val narrow: Either<SignInRequired, Either<Refusal, Ticket>> = local
        assertEquals(Either.Left(SignInRequired), narrow)
    }

    @Test
    fun `attempt preserves cancellation and ordinary exceptions`() = runTest {
        assertEquals(stop.message, assertFailsWith<CancellationException> { outer { selected(client, 4) } }.message)
        val error = IllegalStateException("wire")
        val broken = Renewals.client(HttpClient { throw error }.with(bearer) { "valid" })
        assertEquals(error.message, assertFailsWith<IllegalStateException> { outer { selected(broken, 2) } }.message)
    }
}
