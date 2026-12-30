package http.openapi

import http.*
import http.Method.*
import kotlinx.serialization.json.*
import kotlin.test.*

class DocumentationTest {
    private val read = Endpoint(GET, "users" / Path.int("id"), case(Status.NoContent))

    @Test
    fun `metadata survives wrapping in either order and leaves the original unchanged`() {
        val named = read.documented(summary = "Find", tags = ["Users"], deprecated = true)
        val secured = named.secured(Security.bearer()).documented(description = "By ID", id = "find")
        val given = named.given(Header.int("Version")).documented(description = "By ID", id = "find")
        for (operation in [secured, given]) {
            val result = operationOf(operation)
            assertEquals(JsonPrimitive("Find"), result["summary"])
            assertEquals(JsonPrimitive("By ID"), result["description"])
            assertEquals(JsonPrimitive(true), result["deprecated"])
            assertEquals(JsonPrimitive("find"), result["operationId"])
            assertEquals(Json.parseToJsonElement("""["Users"]"""), result["tags"])
        }
        assertEquals(JsonPrimitive("getUsersId"), operationOf(read)["operationId"])
        assertFalse("summary" in operationOf(read))
        assertEquals(read.encode(3), named.encode(3))
    }

    @Test
    fun `explicit and generated operation IDs share a single namespace`() {
        val info = ApiInfo("Test","1")
        val collision = Endpoint(GET, "users/id", case(Status.NoContent))
        val explicit = Endpoint(POST, "other", case(Status.NoContent)).documented(id = "getUsersId")
        for (other in [collision, explicit]) {
            val failure = assertFailsWith<IllegalArgumentException> { openApi(info, [read, other]) }
            assertContains(failure.message.orEmpty(), "getUsersId")
        }
        val document = openApi(info, [read, collision.documented(id = "literal")])
        assertEquals(JsonPrimitive("literal"), document.at("paths","/users/id","get")["operationId"])
    }
}
