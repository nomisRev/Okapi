package tickets

import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.coroutines.runBlocking
import kotlin.test.*

context(_: Raise<Status.NotFound>)
private fun oneResult(key: Int): Status.NoContent =
    if (key == 1) raise(Status.NotFound) else Status.NoContent

context(_: Raise<Status.NotFound>, _: Raise<Declined>)
private fun twoResult(key: Int): Status.NoContent =
    if (key == 2) raise(Declined(Refusal.SoldOut)) else oneResult(key)

context(_: Raise<Status.NotFound>, _: Raise<Declined>, _: Raise<Expired>)
private fun threeResult(key: Int): Status.NoContent =
    if (key == 3) raise(Expired) else twoResult(key)

private suspend fun result(block: suspend context(Raise<Status.Unauthorized>, Raise<Status.NotFound>, Raise<Declined>, Raise<Expired>) () -> Status.NoContent): String =
    attempt({ block().code.toString() }, { status: Status -> status.code.toString() },
        { declined: Declined -> declined.reason.name }, { _: Expired -> "expired" })

class MatrixTest {
    private val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }

    @Test
    fun `public generated clients round trip every arity with and without input`() = runBlocking {
        var key = 0
        var bodyEntered = false
        val seen = mutableListOf<Int>()
        val http = HttpClient(routes(
            OpenBookings.zero.server { input: Int -> seen += input; Status.NoContent },
            OpenBookings.one.server { input: Int -> seen += input; oneResult(input) },
            OpenBookings.two.server { input: Int -> seen += input; twoResult(input) },
            OpenBookings.three.server { input: Int -> seen += input; threeResult(input) },
            OpenBookings.noZero.server { Status.NoContent },
            OpenBookings.noOne.server { oneResult(key) },
            OpenBookings.noTwo.server { twoResult(key) },
            OpenBookings.noThree.server { threeResult(key) },
            OpenBookings.unitInput.server { value: Unit -> assertEquals(Unit, value); Status.NoContent },
            OpenBookings.body.server { _: Int -> bodyEntered = true; Status.NoContent },
        ))
        val client = OpenBookings.client(http)
        assertEquals(Status.NoContent, client.unitInput(Unit))
        for (next in 0..3) {
            key = next
            assertEquals(Status.NoContent, client.zero(key))
            assertEquals(Status.NoContent, client.noZero())
            val one = if (key == 1) "404" else "204"
            val two = if (key == 2) "SoldOut" else one
            val three = if (key == 3) "expired" else two
            assertEquals(one, result { client.one(key) })
            assertEquals(one, result { client.noOne() })
            assertEquals(two, result { client.two(key) })
            assertEquals(two, result { client.noTwo() })
            assertEquals(three, result { client.three(key) })
            assertEquals(three, result { client.noThree() })
        }
        assertEquals((0..3).flatMap { key -> List(4) { key } }, seen)
        // Literal paths remain whole segments; malformed captured input uses its declared policy.
        val control = HttpClient(routes(Endpoint.post { "public-zero" / int("key") }
            .returns(Status.NoContent).server { _: Int -> Status.NoContent }))
        val malformed = Request(Method.POST, ["public-zero", "bad"])
        assertEquals(control(malformed).status, http(malformed).status)
        assertEquals(Status.NotFound, http(Request(Method.POST, ["public-two", "bad"])).status)
        assertEquals(Status.NotFound, http(Request(Method.GET, ["public-no-zero", "extra"])).status)
        assertEquals(Status.NotFound, http(Request(Method.POST, ["public-body"],
            headers = ["Content-Type" to "application/json"], body = Content("invalid JSON"))).status)
        assertFalse(bodyEntered)
    }

    @Test
    fun `secured generated clients keep auth at every arity and omit absent input`() = runBlocking {
        var key = 0
        val seen = mutableListOf<String>()
        context(_: Raise<Status.Unauthorized>)
        fun buyer(principal: String, input: Int) {
            seen += "$principal:$input"
            if (input == 4) raise(Status.Unauthorized)
        }
        val http = HttpClient(routes(
            BoundBookings.health.server { Status.NoContent },
            BoundBookings.zero.server(auth) { principal, input -> buyer(principal, input); Status.NoContent },
            BoundBookings.one.server(auth) { principal, input -> buyer(principal, input); oneResult(input) },
            BoundBookings.two.server(auth) { principal, input -> buyer(principal, input); twoResult(input) },
            BoundBookings.three.server(auth) { principal, input -> buyer(principal, input); threeResult(input) },
            BoundBookings.noZero.server(auth) { principal -> buyer(principal, key); Status.NoContent },
            BoundBookings.noOne.server(auth) { principal -> buyer(principal, key); oneResult(key) },
            BoundBookings.noTwo.server(auth) { principal -> buyer(principal, key); twoResult(key) },
            BoundBookings.noThree.server(auth) { principal -> buyer(principal, key); threeResult(key) },
            BoundBookings.unitInput.server(auth) { principal, input ->
                assertEquals("Ada", principal)
                assertEquals(Unit, input)
                Status.NoContent
            },
        ))
        val unbound = BoundBookings.client(http)
        assertEquals(Status.NoContent, unbound.health())
        for (suffix in ["zero", "one", "two", "three"]) {
            for (request in [Request(Method.GET, ["secure-no-$suffix"]), Request(Method.POST, ["secure-$suffix", "0"])]) {
                val response = http(request)
                assertEquals(Status.Unauthorized, response.status)
                assertNotNull(response.headers["WWW-Authenticate"])
            }
        }
        assertTrue(seen.isEmpty())
        val client = unbound.with(OfficeToken("Ada"))
        assertEquals("204", result { client.unitInput(Unit) })
        assertEquals(Status.NoContent, client.health())
        for (next in 0..4) {
            key = next
            val zero = if (key == 4) "401" else "204"
            val one = if (key == 1) "404" else zero
            val two = if (key == 2) "SoldOut" else one
            val three = if (key == 3) "expired" else two
            assertEquals(zero, result { client.zero(key) })
            assertEquals(zero, result { client.noZero() })
            assertEquals(one, result { client.one(key) })
            assertEquals(one, result { client.noOne() })
            assertEquals(two, result { client.two(key) })
            assertEquals(two, result { client.noTwo() })
            assertEquals(three, result { client.three(key) })
            assertEquals(three, result { client.noThree() })
        }
        assertEquals((0..4).flatMap { key -> List(8) { "Ada:$key" } }, seen)
    }

    @Test
    fun `no-input OpenAPI matches the tagged control for every arity`() {
        val public: List<Operation> = [
            Endpoint.get("public-no-zero").id("noZero").returns(Status.NoContent),
            Endpoint.get("public-no-one").id("noOne").errors(missingHold).returns(Status.NoContent),
            Endpoint.get("public-no-two").id("noTwo").errors(missingHold, declinedHold).returns(Status.NoContent).base,
            Endpoint.get("public-no-three").id("noThree").errors(commonErrors.errors(expiredBooking)).returns(Status.NoContent).base,
        ]
        val secured: List<Operation> = [
            Endpoint.secured(bearer).errors(Status.Unauthorized).get("secure-no-zero").id("noZero").returns(Status.NoContent).operation,
            Endpoint.secured(bearer).errors(Status.Unauthorized).get("secure-no-one").id("noOne").errors(missingHold).returns(Status.NoContent).operation,
            Endpoint.secured(bearer).errors(Status.Unauthorized).get("secure-no-two").id("noTwo").errors(commonErrors).returns(Status.NoContent).base.operation,
            Endpoint.secured(bearer).errors(Status.Unauthorized).get("secure-no-three").id("noThree").errors(commonErrors.errors(expiredBooking)).returns(Status.NoContent).base.operation,
        ]
        val actualPublic: List<Operation> = [OpenBookings.noZero, OpenBookings.noOne, OpenBookings.noTwo, OpenBookings.noThree]
        val actualSecured: List<Operation> = [BoundBookings.noZero, BoundBookings.noOne, BoundBookings.noTwo, BoundBookings.noThree]
        val info = ApiInfo("Bookings", "1")
        assertEquals(openApi(info, public), openApi(info, actualPublic))
        assertEquals(openApi(info, secured), openApi(info, actualSecured))
    }

    @Test
    fun `zero-error no-input calls still propagate unexpected status and transport failure`() = runBlocking {
        val unexpected = OpenBookings.client(HttpClient { Response(Status.Accepted) })
        assertFailsWith<UnexpectedStatus> { unexpected.noZero() }
        val failure = IllegalStateException("transport failure")
        val broken = OpenBookings.client(HttpClient { throw failure })
        assertEquals(failure.message, assertFailsWith<IllegalStateException> { broken.noZero() }.message)
    }
}
