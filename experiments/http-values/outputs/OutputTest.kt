package tickets

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import arrow.core.raise.Raise
import arrow.core.raise.either
import arrow.core.raise.recover
import arrow.core.raise.withError
import http.*
import http.openapi.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

private val customers = Authentication(bearer, unauthenticated = { Unauthorized }) { token ->
    if (token != "valid") raise(Unauthorized)
    "clerk"
}

context(errors: Raise<Shared>)
private fun findHold(key: Int): Ticket = when (key) {
    0 -> errors.raise(Missing(key))
    1 -> errors.raise(Limited(30))
    else -> Ticket(key)
}

context(_: Raise<Unauthorized>, _: Raise<ConfirmFailure>)
private suspend fun OrdersClient.buy(key: Int): Ticket {
    val hold = lookup(key)
    return confirm(hold.key to Order(2))
}

private sealed interface LocalFailure
private data class Remote(val reason: Shared) : LocalFailure
private data object Denied : LocalFailure

class OutputTest {
    private val serve = routes(
        Orders.lookup.server(customers) { _, key -> findHold(key) },
        Orders.confirm.server(customers) { _, [key, order] ->
            val hold = findHold(key)
            if (order.seats < 1 || key == 2) raise(Expired)
            hold
        },
        Orders.cancel.server(customers) { _, key ->
            findHold(key)
            if (key == 2) raise(AlreadyUsed)
        },
    )
    private val api = Orders.client(HttpClient(serve).with(bearer) { "valid" })

    @Test
    fun `shared cases round trip through nested outputs`() = runTest {
        suspend fun buy(key: Int): Either<ConfirmFailure, Ticket> = either {
            recover({ api.buy(key) }) { _: Unauthorized -> fail("access") }
        }
        assertEquals(Either.Left(Missing(0)), buy(0))
        assertEquals(Either.Left(Limited(30)), buy(1))
        assertEquals(Either.Left(Expired), buy(2))
        assertEquals(Either.Right(Ticket(3)), buy(3))
        val denied = Orders.client(HttpClient(serve).with(bearer) { "invalid" })
        val result: Either<Unauthorized, Ticket> = either {
            recover({ denied.buy(2) }) { _: ConfirmFailure -> fail("business logic") }
        }
        assertEquals(Either.Left(Unauthorized), result)
        val reply = serve(Orders.confirm.encode(1 to Order(2), "valid"))
        assertEquals(Status.TooManyRequests, reply.status)
        assertEquals("30", reply.headers["Retry-After"])
        val direct: Either<ConfirmFailure, Ticket> = either {
            recover({ api.confirm(0 to Order(1)) }) { _: Unauthorized -> fail("access") }
        }
        assertEquals(Either.Left(Missing(0)), direct)
    }

    @Test
    fun `two siblings independently give 409 different meanings`() = runTest {
        suspend fun cancel(key: Int): Either<CancelFailure, Unit> = either {
            recover({ api.cancel(key) }) { _: Unauthorized -> fail("access") }
        }
        assertEquals(Either.Left(Missing(0)), cancel(0))
        assertEquals(Either.Left(Limited(30)), cancel(1))
        assertEquals(Either.Left(AlreadyUsed), cancel(2))
        assertEquals(Either.Right(Unit), cancel(3))
        assertEquals(Status.Conflict, confirmation.response(Expired).status)
        assertEquals(Status.Conflict, cancellation.response(AlreadyUsed).status)
    }

    @Test
    fun `OpenAPI stays narrow and inherits descriptions and headers`() {
        val paths = openApi(ApiInfo("Orders", "1"), Orders.operations).getValue("paths").jsonObject
        fun responses(path: String, verb: String) = paths.getValue("/orders/{key}$path").jsonObject
            .getValue(verb).jsonObject.getValue("responses").jsonObject
        val read = responses("", "get")
        val write = responses("/confirm", "post")
        assertFalse("409" in read)
        assertTrue("409" in write)
        assertTrue("409" in responses("/cancel", "post"))
        assertEquals("Hold not found", write.getValue("404").jsonObject.getValue("description").jsonPrimitive.content)
        assertEquals(read.getValue("429"), write.getValue("429"))
        assertTrue(write.getValue("429").jsonObject.getValue("headers").jsonObject.keys.any {
            it.equals("Retry-After", ignoreCase = true)
        })
        assertEquals([Status.NotFound, Status.TooManyRequests], Orders.lookup.errors.cases.map { it.status })
    }

    @Test
    fun `one malformed policy survives a nested output`() = runTest {
        val errors = Cases.ConfirmFailure(shared.malformed { Missing(-1) }, case(Status.Conflict))
        val endpoint = Endpoint.post("raw").parameters { json<Order>() }.errors(errors).returns(noContent())
        val response = routes(endpoint.server { _ -> fail("read malformed input") })(
            endpoint.encode(Order(2)).copy(body = Content("{"))
        )
        assertEquals(Status.NotFound, response.status)
        assertEquals(missing.response(Missing(-1)).body, response.body)
        val other = case(Status.Conflict).transform({ Expired }, {}).malformed { Expired }
        assertFailsWith<IllegalStateException> {
            output<ConfirmFailure, Shared, Expired>(shared.malformed { Missing(-1) }, other) { Expired.right() }
        }
    }

    @Test
    fun `overlapping cases fail within one operation`() {
        val clash = assertFailsWith<IllegalStateException> {
            Cases.ConfirmFailure(shared, case(Status.NotFound))
        }
        assertContains(clash.message.orEmpty(), "404")
        assertFailsWith<IllegalStateException> {
            authenticated.get("bad").errors(Cases.ConfirmFailure(shared, case(Status.Unauthorized))).returns(noContent())
        }
    }

    @Test
    fun `independent module can wrap a whole family once`() = runTest {
        val remote = shared.transform(::Remote, Remote::reason)
        val denied = case(Status.Forbidden).transform({ Denied }, {})
        val errors: Output<LocalFailure> = output(remote, denied) { failure ->
            when (failure) {
                is Remote -> failure.left()
                Denied -> Denied.right()
            }
        }
        val endpoint = Endpoint.get { "local" / int("key") }.errors(errors).returns(ok(json<Ticket>()))
        val route = endpoint.server { key ->
            if (key == 2) raise(Denied)
            withError(::Remote) { findHold(key) }
        }
        val call = endpoint.client(HttpClient(routes(route)))
        val result = either { call(1) }
        assertEquals(Either.Left(Remote(Limited(30))), result)
        val forbidden = either { call(2) }
        assertEquals(Either.Left(Denied), forbidden)
    }

    @Test
    fun `handwritten dispatch matches the generated contract`() = runTest {
        val endpoint = Endpoint.get { "raw" / int("key") }.errors(manualConfirm).returns(noContent())
        val route = endpoint.server { key ->
            findHold(key)
            raise(Expired)
        }
        val call = endpoint.client(HttpClient(routes(route)))
        for ([key, reason] in listOf<ConfirmFailure>(Missing(0), Limited(30), Expired).withIndex()) {
            val result = either { call(key) }
            assertEquals(Either.Left(reason), result)
            val actual = manualConfirm.response(reason)
            val expected = confirmation.response(reason)
            assertEquals(expected.status, actual.status)
            assertEquals(expected.headers, actual.headers)
            assertEquals(expected.body, actual.body)
        }
    }
}
