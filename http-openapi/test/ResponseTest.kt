package http.openapi

import http.*
import http.Method.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class ResponseTest {
    @Test
    fun `automatic responses match the server for malformed oversized and unsupported requests`() = runTest {
        val save = Endpoint(POST, "save", noContent()) { json<Int>().limit(3) }
        val server = routes(save.server { _ -> Unit })
        val responses = operationOf(save).at("responses")
        assertEquals(setOf("204", "400", "413", "415"), responses.keys)
        for ((status, input) in listOf(400 to "no", 413 to "1234", 415 to "3")) {
            val type = if (status == 415) "text/plain" else "application/json"
            val response = server(Request(POST, listOf("save"), headers = ["Content-Type" to type], body = Content(input)))
            assertEquals(status, response.status.code)
            assertEquals(response.headers["Content-Type"], responses.at("$status","content").keys.single())
        }
    }

    @Test
    fun `malformed delegates all three failures to the declared cases`() = runTest {
        val errors = case(Status.UnprocessableContent).malformed { Unit }
        val save = Endpoint(POST, "save", noContent(), errors) { json<Int>().limit(3) }
        val server = routes(save.server { _ -> Unit })
        assertEquals(setOf("204", "422"), operationOf(save).at("responses").keys)
        for (input in listOf("no", "1234", "3")) {
            val type = if (input == "3") "text/plain" else "application/json"
            val response = server(Request(POST, listOf("save"), headers = ["Content-Type" to type], body = Content(input)))
            assertEquals(Status.UnprocessableContent, response.status)
        }
    }

    @Test
    fun `a declared status wins and a raw stream has no implicit read limit`() {
        val save = Endpoint(POST, "save", noContent(), case(Status.BadRequest, json<Int>()).description("Invalid")) { stream() }
        val responses = operationOf(save).at("responses")
        assertEquals(setOf("204", "400", "415"), responses.keys)
        assertEquals(JsonPrimitive("Invalid"), responses.at("400")["description"])
        assertEquals(setOf("application/json"), responses.at("400","content").keys)
        val limited = Endpoint(POST, "save", noContent()) { stream().byteSize(max = 5) }
        assertContains(operationOf(limited).at("responses").keys, "413")
    }
}
