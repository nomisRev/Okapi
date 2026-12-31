package tickets

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import arrow.core.raise.recover
import arrow.core.raise.withError
import http.*
import http.openapi.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

private val staff = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
    if (token != "valid") raise(Unauthorized)
    "clerk"
}

class CompositionTest {
    @Test
    fun `access and operation failures stay distinct`() = runTest {
        var handled = 0
        val route = Staff.confirm.server(staff) { user, [key, order] ->
            assertEquals("clerk", user)
            handled++
            if (order.seats < 1) raise(Refusal.Expired)
            Ticket(key)
        }
        val server = routes(route, Staff.lookup.server(staff) { _, key -> Ticket(key) })
        fun client(token: String) = Staff.client(HttpClient(server).with(bearer) { token }) { SignInRequired }
        val valid = client("valid")
        val invalid = client("invalid")
        val denied: Either<BookingFailure, Ticket> = either { invalid.confirm(1 to Order(2)) }
        assertEquals(Either.Left(SignInRequired), denied)
        assertSame(Staff.confirm.operation, route.operation)
        val missing = server(Request(Method.POST, ["staff", "holds", "1", "confirm"]))
        assertEquals(Status.Unauthorized, missing.status)
        assertEquals("Bearer", missing.headers["WWW-Authenticate"])
        assertEquals(0, handled)
        val expired: Either<BookingFailure, Ticket> = either { valid.confirm(1 to Order(0)) }
        assertEquals(Either.Left(Refusal.Expired), expired)
        val ticket = either { valid.confirm(7 to Order(1)) }
        assertEquals(Either.Right(Ticket(7)), ticket)
        assertEquals(2, handled)

        val access: Either<SignInRequired, Ticket> = either { invalid.lookup(7) }
        assertEquals(Either.Left(SignInRequired), access)
        val found = either { valid.lookup(7) }
        assertEquals(Either.Right(Ticket(7)), found)
    }

    @Test
    fun `OpenAPI inherits only the shared failures`() {
        val paths = openApi(ApiInfo("Staff", "1"), Staff.operations).getValue("paths").jsonObject
        val confirm = paths.getValue("/staff/holds/{key}/confirm").jsonObject.getValue("post").jsonObject
        val lookup = paths.getValue("/staff/holds/{key}").jsonObject.getValue("get").jsonObject
        assertEquals("confirm", confirm.getValue("operationId").jsonPrimitive.content)
        assertTrue(confirm.getValue("security").jsonArray.isNotEmpty())
        assertEquals(lookup.getValue("security"), confirm.getValue("security"))
        assertEquals([Status.Unauthorized], Staff.lookup.accessErrors.cases.map { it.status })
        assertTrue(Staff.lookup.errors.cases.isEmpty())
        assertEquals([Status.Conflict], Staff.confirm.errors.cases.map { it.status })
        // The writer also lists transport-level responses for credentials and request bodies.
        val read: Set<String> = ["200", "400", "401"]
        val write: Set<String> = ["200", "400", "401", "409", "413", "415"]
        assertEquals(read, lookup.getValue("responses").jsonObject.keys)
        assertEquals(write, confirm.getValue("responses").jsonObject.keys)
    }

    @Test
    fun `an ambiguous response fails when composing`() {
        val overlap = assertFailsWith<IllegalStateException> {
            authenticated.get { "invalid" }.errors(case(Status.Unauthorized, text())).returns(ok(text()))
        }
        assertContains(overlap.message.orEmpty(), "401")
        val second = assertFailsWith<IllegalStateException> {
            Endpoint.secured(bearer).errors(case(Status.Unauthorized).malformed { })
                .post { "invalid" }.errors(case(Status.BadRequest).malformed { }).returns(noContent())
        }
        assertContains(second.message.orEmpty(), "malformed")
    }

    @Test
    fun `a shared request can finish with different results`() = runTest {
        val request = authenticated.get { "queue" }
        val count = request.returns(ok(json<Int>()))
        val next = request.errors(case(Status.Conflict, json<Refusal>())).id("next").returns(ok(json<Ticket>()))
        assertNull(count.documentation.id)
        assertEquals("next", next.documentation.id)
        assertEquals([Status.Unauthorized], count.accessErrors.cases.map { it.status })
        val server = routes(next.server(staff) { user ->
            assertEquals("clerk", user)
            raise(Refusal.Expired)
        })
        val reply = server(next.encode(Unit, "valid"))
        assertEquals(Status.Conflict, reply.status)
    }

    @Test
    fun `a local malformed response retains its codec and ID`() = runTest {
        val create = authenticated.post { "create" }.id("example")
            .parameters { json<Order>() }
            .errors(case(Status.BadRequest, text()).malformed { "bad body" })
            .returns(noContent())
        val server = routes(create.server(staff) { _, _ -> fail("invalid input reached the handler") })
        val request = create.encode(Order(2), "valid").copy(body = Content("{"))
        val reply = server(request)
        assertEquals(Status.BadRequest, reply.status)
        assertEquals(Content("bad body"), reply.body)
        assertEquals("example", create.documentation.id)
    }
}

context(_: Raise<Unauthorized>, _: Raise<Refusal>)
private suspend fun book(client: StaffClient<Unauthorized>, seats: Int): Ticket {
    val held = client.lookup(7)
    return client.confirm(held.key to Order(seats))
}

context(_: Raise<BookingFailure>)
private suspend fun reserve(client: StaffClient<SignInRequired>, seats: Int): Ticket {
    val held = client.lookup(7)
    return client.confirm(held.key to Order(seats))
}

context(_: Raise<Unauthorized>, _: Raise<Refusal>)
private suspend fun DeskClient.book(seats: Int): Ticket {
    val held = lookup(7)
    return confirm(held.key to Order(seats))
}

context(errors: Raise<BookingFailure>)
private suspend fun checkout(client: DeskClient, seats: Int): Ticket =
    errors.withError({ _: Unauthorized -> SignInRequired }) { client.book(seats) }

class WorkflowTest {
    private val server = routes(
        Staff.lookup.server(staff) { _, key -> Ticket(key) },
        Staff.confirm.server(staff) { _, [key, order] ->
            if (order.seats < 1) raise(Refusal.Expired)
            Ticket(key)
        },
    )
    private fun http(token: () -> String) = HttpClient(server).with(bearer) { token() }

    @Test
    fun `one application context covers both calls`() = runTest {
        val valid = Staff.client(http { "valid" }) { SignInRequired }
        val invalid = Staff.client(http { "invalid" }) { SignInRequired }
        val confirmed = either { reserve(valid, 1) }
        val refused = either { reserve(valid, 0) }
        val denied = either { reserve(invalid, 1) }
        assertEquals(Either.Right(Ticket(7)), confirmed)
        assertEquals(Either.Left(Refusal.Expired), refused)
        assertEquals(Either.Left(SignInRequired), denied)
        val inferred = either { valid.confirm(7 to Order(0)) }
        val precise: Either<BookingFailure, Ticket> = inferred
        assertEquals(refused, precise)
    }

    @Test
    fun `separate contexts let callers recover either source independently`() = runTest {
        val transport = http { "valid" }
        val client = Staff.client(transport)
        val lookup: suspend context(Raise<Unauthorized>) (Int) -> Ticket = client.lookup
        val confirm: suspend context(Raise<Unauthorized>, Raise<Refusal>) (Pair<Int, Order>) -> Ticket =
            Staff.confirm.client(transport)
        val result: Either<Refusal, Ticket> = either {
            recover({ confirm(lookup(7).key to Order(0)) }) { _: Unauthorized -> fail("access denied") }
        }
        assertEquals(Either.Left(Refusal.Expired), result)
        val other: Either<Unauthorized, Ticket> = either {
            recover({ book(client, 0) }) { _: Refusal -> Ticket(42) }
        }
        assertEquals(Either.Right(Ticket(42)), other)
    }

    @Test
    fun `ordinary groups can map access at the call site`() = runTest {
        val valid = Desk.client(http { "valid" })
        val invalid = Desk.client(http { "invalid" })
        val good = either { checkout(valid, 1) }
        val denied = either { checkout(invalid, 1) }
        val refused = either { checkout(valid, 0) }
        assertEquals(Either.Right(Ticket(7)), good)
        assertEquals(Either.Left(SignInRequired), denied)
        assertEquals(Either.Left(Refusal.Expired), refused)

        val recovered: Either<Refusal, Ticket> = either {
            recover({ invalid.confirm(7 to Order(1)) }) { _: Unauthorized -> Ticket(42) }
        }
        assertEquals(Either.Right(Ticket(42)), recovered)
    }

    @Test
    fun `identical payload types can be distinguished at binding`() = runTest {
        val submit = Endpoint.secured(bearer).errors(case(Status.Unauthorized, text()))
            .post("submit").parameters { text() }.errors(case(Status.Conflict, text())).returns(ok(text()))
        val auth = Authentication(bearer, unauthenticated = { "missing" }) { token ->
            if (token != "valid") raise("denied")
            token
        }
        val server = routes(submit.server(auth) { _, _ -> raise("conflict") })
        fun client(token: String) = submit.client(HttpClient(server).with(bearer) { token }) { Unauthorized }
        val denied: Either<String, String> = either {
            recover({ client("invalid")("body") }) { _: Unauthorized -> "login" }
        }
        val refused: Either<String, String> = either {
            recover({ client("valid")("body") }) { _: Unauthorized -> "login" }
        }
        assertEquals(Either.Right("login"), denied)
        assertEquals(Either.Left("conflict"), refused)
    }

    @Test
    fun `a workflow can lose access on the second call and reuse the client`() = runTest {
        var calls = 0
        var redirects = 0
        val client = Staff.client(http { if (++calls == 2) "invalid" else "valid" })
        suspend fun run(): Either<Refusal, String> = either {
            recover({
                book(client, 1)
                "confirmed"
            }) { _: Unauthorized ->
                redirects++
                "login"
            }
        }
        assertEquals(Either.Right("login"), run())
        assertEquals(2, calls)
        assertEquals(Either.Right("confirmed"), run())
        assertEquals(4, calls)
        assertEquals(1, redirects)
    }
}
