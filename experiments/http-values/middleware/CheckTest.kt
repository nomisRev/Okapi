package tickets

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import arrow.core.raise.recover
import arrow.core.raise.withError
import http.*
import http.openapi.*
import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

private val users = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
    if (token != "valid") raise(Unauthorized)
    "clerk"
}

context(_: Raise<Unauthorized>, _: Raise<Admission>, _: Raise<Refusal>)
private suspend fun SalesClient.book(seats: Int): Ticket {
    val hold = lookup(7)
    return confirm(hold.key to Order(seats))
}

context(errors: Raise<BookingFailure>)
private suspend fun checkout(client: SalesClient, seats: Int): Ticket =
    errors.withError({ _: Unauthorized -> SignInRequired }) { client.book(seats) }

// Control experiment. Split the two policy reasons at the caller boundary.
context(_: Raise<Unauthorized>, closed: Raise<Closed>, limit: Raise<Limited>, _: Raise<Refusal>)
private suspend fun SalesClient.split(): Ticket =
    recover({ confirm(7 to Order(1)) }) { rejection: Admission ->
        when (rejection) {
            Closed -> closed.raise(Closed)
            is Limited -> limit.raise(rejection)
        }
    }

class CheckTest {
    private val calls = mutableListOf<String>()
    private var open = true
    private var remaining = 1

    private val hours: Check<String, Closed> = { user ->
        assertEquals("clerk", user)
        calls.add("hours")
        if (!open) raise(Closed)
    }

    private val limit: Check<String, Limited> = { user ->
        assertEquals("clerk", user)
        calls.add("limit")
        if (remaining <= 0) raise(Limited(30))
    }

    private val route = Sales.confirm.server(users.check(hours, limit)) { _, [key, order] ->
        calls.add("handler")
        if (order.seats < 1) raise(Refusal.Expired)
        Ticket(key)
    }
    private val serve = routes(route, Sales.lookup.server(users.check(limit)) { _, key -> Ticket(key) })

    private fun client(token: String = "valid") = Sales.client(HttpClient(serve).with(bearer) { token })

    @Test
    fun `checks stop before a body read and after authentication`() = runTest {
        assertSame(Sales.confirm.operation, route.operation)
        val unread = Content(flow { fail("read the request body") })
        fun request(token: String) = Sales.confirm.encode(7 to Order(2), token).copy(body = unread)
        open = false
        remaining = 0
        val denied = serve(request("invalid"))
        assertEquals(Status.Unauthorized, denied.status)
        assertNotNull(denied.headers["WWW-Authenticate"])
        assertTrue(calls.isEmpty())
        assertEquals(Status.ServiceUnavailable, serve(request("valid")).status)
        assertEquals(["hours"], calls)
        calls.clear()
        open = true
        val busy = serve(request("valid"))
        assertEquals(Status.TooManyRequests, busy.status)
        assertEquals("30", busy.headers["Retry-After"])
        assertEquals(["hours", "limit"], calls)
        remaining = 1
        val malformed = request("valid").copy(body = Content("{"))
        assertEquals(Status.BadRequest, serve(malformed).status)
        assertFalse("handler" in calls)
    }

    @Test
    fun `three contexts compose across two requests with one application error`() = runTest {
        val api = client()
        val confirm: suspend context(Raise<Unauthorized>, Raise<Admission>, Raise<Refusal>)
            (Pair<Int, Order>) -> Ticket = api.confirm
        suspend fun submit(seats: Int, client: SalesClient = api): Either<BookingFailure, Ticket> =
            either { checkout(client, seats) }
        val success = submit(2)
        assertEquals(Either.Right(Ticket(7)), success)
        assertEquals(["limit", "hours", "limit", "handler"], calls)
        assertEquals(Either.Left(Refusal.Expired), submit(0))
        open = false
        assertEquals(Either.Left(Closed), submit(1))
        remaining = 0
        assertEquals(Either.Left(Limited(30)), submit(1))
        assertEquals(Either.Left(SignInRequired), submit(1, client("invalid")))
        val direct: Either<BookingFailure, Ticket> = either {
            recover({ confirm(7 to Order(2)) }) { _: Unauthorized -> raise(SignInRequired) }
        }
        assertEquals(Either.Left(Closed), direct)
    }

    @Test
    fun `four independent contexts work through an explicit split`() = runTest {
        suspend fun submit(): Either<BookingFailure, Ticket> = either {
            recover({ client().split() }) { _: Unauthorized -> raise(SignInRequired) }
        }
        assertEquals(Either.Right(Ticket(7)), submit())
        remaining = 0
        assertEquals(Either.Left(Limited(30)), submit())
        open = false
        assertEquals(Either.Left(Closed), submit())
        val result: Either<BookingFailure, Ticket> = either {
            recover({
                recover({ client().split() }) { _: Closed -> Ticket(42) }
            }) { _: Unauthorized -> raise(SignInRequired) }
        }
        assertEquals(Either.Right(Ticket(42)), result)
    }

    @Test
    fun `only declared rejections reach OpenAPI`() {
        val paths = openApi(ApiInfo("Sales", "1"), Sales.operations).getValue("paths").jsonObject
        val read = paths.getValue("/sales/{key}").jsonObject.getValue("get").jsonObject
        val write = paths.getValue("/sales/{key}/confirm").jsonObject.getValue("post").jsonObject
        fun responses(operation: JsonObject) = operation.getValue("responses").jsonObject
        assertEquals(setOf("200", "400", "401", "429"), responses(read).keys)
        assertEquals(setOf("200", "400", "401", "409", "413", "415", "429", "503"), responses(write).keys)
        assertTrue(responses(write).getValue("429").jsonObject.getValue("headers").jsonObject.keys.any {
            it.equals("Retry-After", ignoreCase = true)
        })
        assertEquals("confirm", write.getValue("operationId").jsonPrimitive.content)
    }

    @Test
    fun `overlapping statuses fail at construction`() {
        assertFailsWith<IllegalStateException> {
            authenticated.check(quota).get("bad").errors(case(Status.TooManyRequests)).returns(noContent())
        }
        assertFailsWith<IllegalStateException> {
            authenticated.check(case(Status.Unauthorized)).get("bad").returns(noContent())
        }
    }

    @Test
    fun `quota alone needs neither Closed nor Refusal`() = runTest {
        val lookup: suspend context(Raise<Unauthorized>, Raise<Limited>) (Int) -> Ticket = client().lookup
        remaining = 0
        val denied: Either<Limited, Ticket> = either {
            recover({ lookup(7) }) { _: Unauthorized -> fail("access denied") }
        }
        assertEquals(Either.Left(Limited(30)), denied)
    }

    @Test
    fun `cancellation escapes the check`() = runTest {
        val stop = CancellationException("stop")
        val cancel: Check<String, Limited> = { throw stop }
        val server = routes(Sales.lookup.server(users.check(cancel)) { _, _ -> fail("reached handler") })
        val request = Sales.lookup.encode(7, "valid")
        assertSame(stop, assertFailsWith<CancellationException> { server(request) })
    }
}
