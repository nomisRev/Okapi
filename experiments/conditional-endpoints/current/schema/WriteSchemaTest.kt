package current.schema

import current.contract.*
import fixed.RequiredMatch
import fixed.requiredMatch
import http.*
import http.cache.EntityTag
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*

class WriteSchemaTest {
    // Both endpoints describe the same URI. Document and mount one policy at a time.
    private fun put(endpoint: Operation): JsonObject =
        openApi(ApiInfo("Products", "1"), [endpoint]).at("paths", "/products/{id}", "put")

    private fun JsonObject.at(vararg names: String) = names.fold(this) { obj, name -> obj.getValue(name).jsonObject }

    @Test
    fun requiringTheHeaderAloneDoesNotDeclareTheResponse() = runTest {
        val unchecked = Endpoint.put("unchecked").parameters { requiredMatch() }.returns(Status.NoContent)
        val document = openApi(ApiInfo("Products", "1"), [unchecked])
        val operation = document.at("paths", "/unchecked", "put")
        assertFalse("428" in operation.at("responses"))
        val app = routes(unchecked.server { fail("missing header reached the handler") })
        val client = unchecked.client(HttpClient { app(it.copy(headers = it.headers.without("If-Match"))) })
        val error = assertFailsWith<UnexpectedStatus> { client(RequiredMatch(EntityTag.strong("v1"))) }
        assertEquals(Status.PreconditionRequired, error.status)
    }

    @Test
    fun onlyTheRequiredHeaderHasAPreconditionRequiredResponse() {
        fun check(operation: JsonObject, expected: Map<String, Boolean>) {
            val headers = operation.getValue("parameters").jsonArray.map { it.jsonObject }
                .filter { it["in"] == JsonPrimitive("header") }
            assertEquals(expected.size, headers.size)
            for (field in headers) {
                val name = field.getValue("name").jsonPrimitive.content
                assertEquals(JsonPrimitive(expected.getValue(name)), field["required"], name)
                assertEquals(JsonPrimitive("string"), field.at("schema")["type"], name)
            }
            assertEquals("application/json", operation.at("requestBody", "content").keys.single())
            val responses = operation.at("responses")
            val codes: Set<String> = ["200", "400", "412", "413", "415"]
            assertEquals(if (expected.getValue("If-Match")) codes + "428" else codes, responses.keys)
            assertEquals("application/json", responses.at("200", "content").keys.single())
            assertFalse("content" in responses.at("412"))
        }
        check(put(required), mapOf("If-Match" to true, "If-None-Match" to false))
        check(put(optional), mapOf("If-Match" to false, "If-None-Match" to false, "If-Unmodified-Since" to false))
        assertContains(put(required).at("responses", "428").getValue("description").jsonPrimitive.content, "If-Match")
    }

    @Test
    fun eachUnreadableRequestHasTheAdvertisedTextResponse() = runTest {
        val valid = Request(Method.PUT, ["products", "1"],
            headers = ["Content-Type" to "application/json"], body = Content("""{"name":"Keyboard"}"""))
        val tagged = valid.copy(headers = valid.headers + ("If-Match" to "\"v1\""))
        suspend fun check(operation: JsonObject, app: HttpHandler, expectMissing: Boolean) {
            suspend fun verify(code: Int, request: Request) {
                val response = app(request)
                assertEquals(code, response.status.code)
                val content = operation.at("responses", code.toString(), "content")
                val type = content.keys.single()
                assertEquals("text/plain; charset=utf-8", type)
                assertEquals(type, response.headers["Content-Type"])
                assertEquals(JsonPrimitive("string"), content.at(type, "schema")["type"])
            }
            if (expectMissing) verify(428, valid)
            verify(400, valid.copy(headers = valid.headers + ("If-Match" to "broken")))
            verify(413, tagged.copy(body = Content("x".repeat(129))))
            verify(415, tagged.copy(headers = tagged.headers.without("Content-Type") + ("Content-Type" to "text/plain")))
        }
        val store = Store { _, _, _ -> fail("decoder allowed a malformed write to reach storage") }
        check(put(required), routes(requiredRoute(store)), true)
        check(put(optional), routes(optionalRoute(store)), false)
    }
}
