@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.openapi

import http.*
import http.Method.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*

class RepresentationTest {
    @Test fun `each negotiated representation keeps its own rules in either order`() = runTest {
        val plain = text().length(min = 5)
        val encoded = json<String>().length(max = 2)
        for (body in [plain or encoded, encoded or plain]) {
            val echo = Endpoint(POST, "echo", ok(body)) { body }
            val server = routes(echo.server { it })
            val op = operationOf(echo)
            for ([media, value] in ["application/json" to "\"ok\"", "text/plain; charset=utf-8" to "hello"]) {
                val headers: Headers = ["Content-Type" to media, "Accept" to media]
                val response = server(Request(POST, ["echo"], headers = headers, body = Content(value)))
                assertEquals(Status.Ok, response.status)
                assertEquals(value, response.body.decodeToString())
                for (part in [op.at("requestBody"), op.at("responses", "200")]) {
                    val schema = part.at("content", media, "schema")
                    if (media == "application/json") {
                        assertEquals(JsonPrimitive(2), schema["maxLength"])
                        assertEquals(JsonPrimitive(0), schema["minLength"])
                    } else {
                        assertEquals(JsonPrimitive(5), schema["minLength"])
                        assertNull(schema["maxLength"])
                    }
                }
            }
        }
    }

    @Test fun `duplicate media types describe the first matching codec`() = runTest {
        val snake = Format(MediaType.Application.Json, Json { namingStrategy = JsonNamingStrategy.SnakeCase })
        val body = (json or snake)<JsonConfigurationTest.User>()
        val echo = Endpoint(POST, "echo", ok(body)) { body }
        val value = JsonConfigurationTest.User("Sam", JsonConfigurationTest.State.Active)
        val response = routes(echo.server { it })(echo.encode(value))
        assertContains(response.body.decodeToString(), "fullName")
        val doc = document(body)
        for (request in [true, false]) assertContains(doc.resolve(doc.bodySchema(request)).at("properties"), "fullName")
    }

    @Test fun `a query rule in transformed units does not overwrite the wire minimum`() = runTest {
        val read = Endpoint(GET, "n", case(Status.NoContent)) {
            Query.int("n").min(0).transform({ it + 100 }, { it - 100 }).min(101)
        }
        val request = read.encode(101)
        assertEquals("/n?n=1", request.target())
        assertEquals(Status.NoContent, routes(read.server { _ -> Status.NoContent })(request).status)
        assertFailsWith<Rejected> { read.encode(100) }
        val schema = operationOf(read).getValue("parameters").jsonArray.single().jsonObject.at("schema")
        assertEquals(JsonPrimitive(0), schema["minimum"])
    }

    @Test fun `body rules in transformed units still run without narrowing the wire schema`() = runTest {
        val body = json<Int>().min(0).transform({ it + 100 }, { it - 100 }).min(101)
        val echo = Endpoint(POST, "echo", ok(body)) { body }
        val server = routes(echo.server { it })
        assertEquals("1", server(echo.encode(101)).body.decodeToString())
        assertEquals(Status.BadRequest, server(Request(POST, ["echo"], body = Content("0"))).status)
        assertEquals(JsonPrimitive(0), document(body).bodySchema()["minimum"])
    }
}
