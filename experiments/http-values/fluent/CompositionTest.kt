package tickets

import arrow.core.Either
import arrow.core.raise.either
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
        fun client(token: String) = Staff.client(HttpClient(server).with(bearer) { token })
        val valid = client("valid")
        val invalid = client("invalid")
        val denied: Either<SecuredError<Unauthorized, Refusal>, Ticket> = either { invalid.confirm(1 to Order(2)) }
        assertEquals(Either.Left(SecuredError.Access(Unauthorized)), denied)
        val missing = server(Staff.confirm.endpoint.encode(1 to Order(2)))
        assertEquals(Status.Unauthorized, missing.status)
        assertEquals("Bearer", missing.headers["WWW-Authenticate"])
        assertEquals(0, handled)
        val expired = either { valid.confirm(1 to Order(0)) }
        assertEquals(Either.Left(SecuredError.Operation(Refusal.Expired)), expired)
        val ticket = either { valid.confirm(7 to Order(1)) }
        assertEquals(Either.Right(Ticket(7)), ticket)
        assertEquals(2, handled)

        val access: Either<Unauthorized, Ticket> = either { invalid.lookup(7) }
        assertEquals(Either.Left(Unauthorized), access)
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
        assertEquals([Status.Unauthorized], Staff.lookup.endpoint.errors.cases.map { it.status })
        assertEquals([Status.Unauthorized, Status.Conflict], Staff.confirm.endpoint.errors.cases.map { it.status })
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
        assertEquals([Status.Unauthorized], count.endpoint.errors.cases.map { it.status })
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
