package tickets

import arrow.core.raise.context.raise
import arrow.core.raise.fold
import http.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

class MixedTest {
    @Test
    fun `a value of type A needs a success map to produce B`() = runBlocking {
        var status: Status = Status.NoContent
        val client = Orders.client(HttpClient { Response(status) }).with(OfficeToken("Ada"))
        for (code in [Status.NoContent, Status.Unauthorized, Status.NotFound]) {
            status = code
            val result: Int = fold(
                block = { client.confirm(1) },
                recover = { s: Status -> s.code },
                transform = { _: Unit -> Status.NoContent.code },
            )
            assertEquals(code.code, result)
        }
    }

    @Test
    fun `public and secured clients decode heterogeneous outputs in either order`() = runBlocking {
        val auth = Authentication(bearer, unauthenticated = { Status.Unauthorized }) { it.value }
        val server = routes(
            Mixed.confirm.server(auth) { _, key ->
                when (key) {
                    1 -> raise(Status.Unauthorized)
                    2 -> raise(Status.NotFound)
                    3 -> raise(Refusal.SoldOut)
                    4 -> raise(Expired)
                    else -> Unit
                }
            },
            Mixed.check.server { key ->
                when (key) {
                    2 -> raise(Status.NotFound)
                    3 -> raise(Refusal.SoldOut)
                    4 -> raise(Expired)
                    else -> Order(key)
                }
            },
        )
        val client = Mixed.client(HttpClient(server)).with(OfficeToken("Ada"))
        for ([key, expected] in ["0", "401", "404", "SoldOut", "expired"].withIndex()) {
            val result = attempt(
                { client.confirm(key); "0" },
                { _: Expired -> "expired" },
                { s: Status -> s.code.toString() },
                { refusal: Refusal -> refusal.name },
            )
            assertEquals(expected, result)
            val check = attempt(
                { client.check(key).seats.toString() },
                { refusal: Refusal -> refusal.name },
                { _: Expired -> "expired" },
                { s: Status.NotFound -> s.code.toString() },
            )
            assertEquals(if (key == 1) "1" else expected, check)
        }
        val paths = openApi(ApiInfo("Orders", "1"), Mixed.operations).getValue("paths").jsonObject
        for (path in ["/mixed/{key}", "/check/{key}"]) {
            val responses = paths.getValue(path).jsonObject.getValue("post").jsonObject.getValue("responses").jsonObject
            assertTrue("404" in responses && "410" in responses)
            val conflict = responses.getValue("409").jsonObject
            assertEquals("Seat unavailable", conflict.getValue("description").jsonPrimitive.content)
            assertTrue("application/json" in conflict.getValue("content").jsonObject)
        }
    }
}

class DistinctTest {
    @Test
    fun `a nonadjacent duplicate fails before returns`() {
        assertFailsWith<IllegalStateException> {
            Endpoint.get("dup").errors(Status.Gone)
                .errors(case(Status.Conflict, json<Refusal>()))
                .errors(Status.Gone)
        }
    }

    @Test
    fun `distinct contracts can still reinterpret the same payload type`() = runBlocking {
        val upstream = Endpoint.get("source").errors(case(Status.Unauthorized)).returns(Status.NoContent)
        val local = Endpoint.get("local").errors(case(Status.NotFound)).returns(Status.NoContent)
        val call = upstream.client(HttpClient { Response(Status.Unauthorized) })
        val proxy = routes(local.server { call() })
        assertEquals(Status.NotFound, proxy(local.encode(Unit)).status)
    }
}
