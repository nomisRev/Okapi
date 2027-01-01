package http.openapi

import http.*
import http.Method.*
import http.openapi.JsonConfigurationTest.User
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import java.io.File
import kotlin.test.*

// Preserve the selected status and media type for the independent validator.
class ExchangeTest {
    @Test fun `the negotiated response and malformed input use different representations`() = runTest {
        val body = text().length(min = 5) or json<String>().length(max = 2)
        val echo = Endpoint(POST, "echo", ok(body), case(Status.BadRequest, json<Int>())) { body }
        val server = routes(echo.server { it })
        val read = Endpoint(GET, "n", case(Status.NoContent)) {
            Query.int("n").min(0).transform({ it + 100 }, { it - 100 }).min(101)
        }
        val request = read.encode(101)
        assertEquals(Status.NoContent, routes(read.server { _ -> Status.NoContent })(request).status)
        val events = Endpoint(POST, "events", ok(json<User>())) { json.serverSentEvents<User>() }
        val input = """{"name":"Sam","state":"live"}"""
        val received = routes(events.server { it.single().data })(Request(
            POST, ["events"], headers = ["Content-Type" to "text/event-stream"], body = Content("data: $input\n\n"),
        ))
        assertEquals(Status.Ok, received.status)
        val output = received.body.decodeToString()
        assertEquals("""{"fullName":"Sam","state":"Active"}""", output)

        val calls = buildJsonArray {
            for ([media, value] in ["application/json" to "\"ok\"", "text/plain; charset=utf-8" to "hello", "application/json" to "bad"]) {
                val headers: Headers = ["Content-Type" to media, "Accept" to media]
                val response = server(Request(POST, ["echo"], headers = headers, body = Content(value)))
                assertEquals(if (value == "bad") Status.BadRequest else Status.Ok, response.status)
                addJsonObject {
                    put("status", response.status.code)
                    put("media", response.headers["Content-Type"])
                    put("body", response.body.decodeToString())
                }
            }
        }
        System.getenv("OPENAPI_CONFORMANCE_DIR")?.let { dir ->
            val document = openApi(ApiInfo("HTTP exchanges", "1"), [echo, read, events])
            File(dir, "exchanges.json").writeText(buildJsonObject {
                put("document", document)
                put("calls", calls)
                put("target", request.target())
                put("eventData", input)
                put("reply", Json.parseToJsonElement(output))
            }.toString())
        }
    }
}
