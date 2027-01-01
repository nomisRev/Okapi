package http.openapi

import http.*
import http.Method.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ResponseTest {
    @Test
    fun `fluent endpoints produce the same OpenAPI operations as the constructors`() {
        val info = ApiInfo("Test", "1")
        val conflict = case(Status.Conflict, json<String>())
        val existing = openApi(info, [
            Endpoint(GET, "health", case(Status.NoContent)),
            Endpoint(POST, "orders", created(json<Int>()), conflict) { json<Int>() },
        ])
        val fluent = openApi(info, [
            Endpoint.get("health").returns(Status.NoContent),
            Endpoint.post("orders").parameters { json<Int>() }.errors(conflict).returns(created(json<Int>())),
        ])
        assertEquals(existing, fluent)
        val health = fluent.at("paths", "/health", "get", "responses")
        assertEquals(["204"], health.keys)
        assertFalse("content" in health.at("204"))
        val orders = fluent.at("paths", "/orders", "post", "responses")
        assertEquals(["201", "409", "400", "413", "415"], orders.keys)
        assertEquals(JsonPrimitive("string"), orders.at("409", "content", "application/json", "schema")["type"])
    }

    @Test
    fun `automatic responses match the server for malformed oversized and unsupported requests`() = runTest {
        val save = Endpoint(POST, "save", case(Status.NoContent)) { json<Int>().limit(3) }
        val server = routes(save.server { _ -> Status.NoContent })
        val responses = operationOf(save).at("responses")
        assertEquals(["204", "400", "413", "415"], responses.keys)
        for ([status, input] in [400 to "no", 413 to "1234", 415 to "3"]) {
            val type = if (status == 415) "text/plain" else "application/json"
            val response = server(Request(POST, ["save"], headers = ["Content-Type" to type], body = Content(input)))
            assertEquals(status, response.status.code)
            assertEquals(response.headers["Content-Type"], responses.at("$status","content").keys.single())
        }
    }

    @Test
    fun `malformed delegates all three failures to the declared cases`() = runTest {
        val errors = case(Status.UnprocessableContent).malformed { Status.UnprocessableContent }
        val save = Endpoint(POST, "save", case(Status.NoContent), errors) { json<Int>().limit(3) }
        val server = routes(save.server { _ -> Status.NoContent })
        assertEquals(["204", "422"], operationOf(save).at("responses").keys)
        for (input in ["no", "1234", "3"]) {
            val type = if (input == "3") "text/plain" else "application/json"
            val response = server(Request(POST, ["save"], headers = ["Content-Type" to type], body = Content(input)))
            assertEquals(Status.UnprocessableContent, response.status)
        }
    }

    @Test
    fun `a declared error keeps its description alongside automatic malformed content`() = runTest {
        val save = Endpoint(POST, "save", case(Status.NoContent), case(Status.BadRequest, json<Int>()).description("Invalid")) { json<Int>() }
        val response = routes(save.server { _ -> Status.NoContent })(Request(POST, ["save"], body = Content("x")))
        assertEquals(Status.BadRequest, response.status)
        val responses = operationOf(save).at("responses")
        assertEquals(JsonPrimitive("Invalid"), responses.at("400")["description"])
        val content = responses.at("400", "content")
        assertEquals(JsonPrimitive("integer"), content.at("application/json", "schema")["type"])
        assertEquals(JsonPrimitive("string"), content.at(response.headers["Content-Type"]!!, "schema")["type"])
    }

    @Test
    fun `a raw stream has no implicit read limit`() {
        val save = Endpoint(POST, "save", case(Status.NoContent)) { stream() }
        assertEquals(["204", "400", "415"], operationOf(save).at("responses").keys)
        val limited = Endpoint(POST, "save", case(Status.NoContent)) { stream().byteSize(max = 5) }
        assertContains(operationOf(limited).at("responses").keys, "413")
    }
}
