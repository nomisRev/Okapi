package http.openapi

import http.Endpoint
import http.GeneratedApi
import http.Header
import http.Method
import http.Method.*
import http.Path
import http.Security
import http.Status
import http.case
import http.div
import http.given
import http.fixed
import http.malformed
import http.oneOf
import http.secured
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class OperationTest {
    private val info = ApiInfo("Operations", "1")

    @Test
    fun `each fixed and additional method keeps its own response on each path`() {
        val fixed = mapOf(
            GET to "get", PUT to "put", POST to "post", DELETE to "delete", OPTIONS to "options",
            HEAD to "head", PATCH to "patch", TRACE to "trace", QUERY to "query",
        )
        val extra = [CONNECT, Method("M-SEARCH"), Method("get"), Method("Get"), Method("query"), Method("additionalOperations")]
        val methods = fixed.keys + extra
        val paths = ["/", "/users", "/other"]
        // Interleave paths. A transposition of two methods or paths must change the result.
        val operations = methods.flatMapIndexed { i, method ->
            paths.mapIndexed { j, path -> Endpoint(method, path, case(Status(250 + i * paths.size + j), fixed(Unit))) }
        }
        val document = openApi(info, operations)
        assertEquals(document, openApi(info, operations.reversed()))
        val items = document.getValue("paths").jsonObject
        assertEquals(paths.toSet(), items.keys)
        for ([j, path] in paths.withIndex()) {
            val item = items.getValue(path).jsonObject
            assertEquals(fixed.values.toSet() + "additionalOperations", item.keys)
            val additional = item.getValue("additionalOperations").jsonObject
            assertEquals(extra.map { it.name }.toSet(), additional.keys)
            for ([i, method] in methods.withIndex()) {
                val operation = fixed[method]?.let { item.getValue(it) } ?: additional.getValue(method.name)
                val code = 250 + i * paths.size + j
                val expected = Json.parseToJsonElement("""{"$code":{"description":""}}""")
                assertEquals(expected, operation.jsonObject["responses"], "$method $path")
            }
        }
    }

    @Test
    fun `duplicates are refused across wrappers and equivalent spellings of a path`() {
        for (method in [GET, QUERY, Method("PURGE"), Method("get")]) {
            val read = Endpoint(method, "/users//active/", case(Status.NoContent)).given(Header.int("Version"))
            val other = Endpoint(method, "users/active", case(Status.Ok)).secured(Security.bearer())
            assertFailsWith<IllegalArgumentException> { openApi(info, [read, read]) }
            val failure = assertFailsWith<IllegalArgumentException> { openApi(info, [read, other]) }
            assertContains(failure.message.orEmpty(), "$method /users/active")
        }
    }

    @Test
    fun `the capture type cannot distinguish two operations with the same method and template`() {
        val number = Endpoint(GET, "users" / Path.int("id"), case(Status.NoContent))
        val text = Endpoint(GET, "users" / Path.string("id"), case(Status.NoContent))
        assertFailsWith<IllegalArgumentException> { openApi(info, [number, text]) }
    }

    @OptIn(GeneratedApi::class)
    @Test
    fun `an empty set of cases cannot produce a responses object`() {
        val empty = oneOf<Nothing>([]) { error("No cases") }
        val read = Endpoint(GET, "empty", empty)
        val failure = assertFailsWith<IllegalArgumentException> { openApi(info, [read]) }
        assertContains(failure.message.orEmpty(), "GET /empty")
    }

    @OptIn(GeneratedApi::class)
    @Test
    fun `all success and error cases are documented without choosing a response`() {
        val success = oneOf([case(Status.Created), case(Status.NoContent), case(Status.NotModified)]) { error("No success value") }
        val errors = oneOf([case(Status.NotFound), case(Status.UnprocessableContent), case(Status(599), fixed(Unit))]) {
            error("No error value")
        }.malformed { error("No request") }
        val update = Endpoint(PUT, "files", success, errors)
        val paths = openApi(info, [update]).getValue("paths").jsonObject
        val operation = paths.getValue("/files").jsonObject.getValue("put").jsonObject
        val expected = Json.parseToJsonElement(
            """
            {
              "201": {"description": "Created"},
              "204": {"description": "No Content"},
              "304": {"description": "Not Modified"},
              "404": {"description": "Not Found"},
              "422": {"description": "Unprocessable Content"},
              "599": {"description": ""}
            }
            """,
        )
        assertEquals(expected, operation["responses"])
    }

    @Test
    fun `each status from 100 through 599 keeps its code and reason`() {
        val operations = (100..599).map { code -> Endpoint(GET, "status/$code", case(Status(code), fixed(Unit))) }
        val paths = openApi(info, operations).getValue("paths").jsonObject
        assertEquals(500, paths.size)
        for (code in 100..599) {
            val operation = paths.getValue("/status/$code").jsonObject.getValue("get").jsonObject
            val responses = operation.getValue("responses").jsonObject
            assertEquals(["$code"], responses.keys, "GET /status/$code")
            assertEquals(JsonPrimitive(Status(code).reason.orEmpty()), responses.getValue("$code").jsonObject["description"], "$code")
        }
    }
}
