package http.openapi

import http.Endpoint
import http.Header
import http.Method
import http.Method.*
import http.Pair
import http.Parts
import http.Path
import http.Query
import http.Triple
import http.div
import http.noContent
import http.target
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PathTest {
    private val info = ApiInfo("Paths", "1")

    // OpenAPI 3.2, 4.8.2 and 4.10.1. Check both directions, including duplicate parameters.
    private fun assertCaptures(operation: JsonObject, vararg names: String) {
        val parameters = operation.getValue("parameters").jsonArray.map { it.jsonObject }
            .filter { it["in"] == JsonPrimitive("path") }
        val actual = parameters.map { it.getValue("name").jsonPrimitive }.sortedBy { it.content }
        assertEquals(names.sorted().map { JsonPrimitive(it) }, actual)
        for (parameter in parameters) {
            assertEquals(JsonPrimitive("path"), parameter["in"])
            assertEquals(JsonPrimitive(true), parameter["required"])
            parameter.getValue("schema").jsonObject.getValue("type")
        }
    }

    @Test
    fun `literal paths use the same escaping as request targets`() {
        val targets = mapOf(
            "" to "/",
            "//a///b/" to "/a/b",
            "A-._~9" to "/A-._~9",
            "a b/c+d?#" to "/a%20b/c%2Bd%3F%23",
            "%2F/{id}" to "/%252F/%7Bid%7D",
            "café/🐝" to "/caf%C3%A9/%F0%9F%90%9D",
        )
        for ([path, expected] in targets) {
            val read = Endpoint(GET, path, noContent())
            val paths = openApi(info, [read]).getValue("paths").jsonObject
            assertEquals(expected, paths.keys.single(), path)
            assertEquals(read.encode(Unit).target(), paths.keys.single(), path)
        }
    }

    @Test
    fun `literal braces and captures at different positions are distinct paths`() {
        val literal = Endpoint(GET, "café/{id}/{id}", noContent())
        val first = Endpoint(GET, "café" / Path.int("id") / "{id}", noContent())
        val second = Endpoint(GET, "café/{id}" / Path.int("id"), noContent())
        val both = Endpoint(GET, "café" / Path.int("id") / Path.int("ID"), noContent())
        val paths = openApi(info, [first, second, literal, both]).getValue("paths").jsonObject
        val prefix = "/caf%C3%A9"
        assertEquals(
            setOf("$prefix/%7Bid%7D/%7Bid%7D", "$prefix/{id}/%7Bid%7D", "$prefix/%7Bid%7D/{id}", "$prefix/{id}/{ID}"),
            paths.keys,
        )
        assertCaptures(paths.getValue("$prefix/{id}/{ID}").jsonObject.getValue("get").jsonObject, "id", "ID")
    }

    @Test
    fun `expanding a prefixed template agrees with the client even when inputs are reordered`() {
        val repo = "repos" / Path.string("owner") / Path.int("id")
        val read = Endpoint(GET, "v1" / repo / "a b", noContent()) { owner, id ->
            Parts.Triple(id, Parts.Pair(Query.string("id"), Header.string("owner")), owner)
        }
        val paths = openApi(info, [read]).getValue("paths").jsonObject
        val template = paths.keys.single()
        assertEquals("/v1/repos/{owner}/{id}/a%20b", template)
        val operation = paths.getValue(template).jsonObject.getValue("get").jsonObject
        assertCaptures(operation, "owner", "id")
        val request = read.encode(Triple(42, "q" to "h", "a/b?#"))
        val expanded = template.replace("{owner}", "a%2Fb%3F%23").replace("{id}", "42")
        assertEquals(request.target().substringBefore('?'), expanded)
    }

    @Test
    fun `an additional operation describes all nine captures`() {
        // Jellyfin API, API Guru snapshot census-2026-12-03.
        val path = "Items" / Path.string("itemId") / "Images" / Path.string("imageType") / Path.int("imageIndex") /
            Path.string("tag") / Path.string("format") / Path.int("maxWidth") / Path.int("maxHeight") /
            Path.double("percentPlayed") / Path.int("unplayedCount")
        val operation = Endpoint(Method("PURGE"), path, noContent()) { a, b, c, d, e, f, g, h, i ->
            Parts.Triple(Parts.Triple(a, b, c), Parts.Triple(d, e, f), Parts.Triple(g, h, i))
        }
        val template = "/Items/{itemId}/Images/{imageType}/{imageIndex}/{tag}/{format}" +
            "/{maxWidth}/{maxHeight}/{percentPlayed}/{unplayedCount}"
        val item = openApi(info, [operation]).getValue("paths").jsonObject.getValue(template).jsonObject
        val purge = item.getValue("additionalOperations").jsonObject.getValue("PURGE").jsonObject
        assertCaptures(
            purge, "itemId", "imageType", "imageIndex", "tag", "format",
            "maxWidth", "maxHeight", "percentPlayed", "unplayedCount",
        )
    }

    @Test
    fun `fixed and additional methods can share a template across capture types`() {
        val read = Endpoint(GET, "users" / Path.int("id"), noContent())
        val purge = Endpoint(Method("PURGE"), "users" / Path.string("id"), noContent())
        val paths = openApi(info, [purge, read]).getValue("paths").jsonObject
        assertEquals(setOf("/users/{id}"), paths.keys)
        val item = paths.getValue("/users/{id}").jsonObject
        assertCaptures(item.getValue("get").jsonObject, "id")
        assertCaptures(item.getValue("additionalOperations").jsonObject.getValue("PURGE").jsonObject, "id")
    }

    @Test
    fun `changing only the last capture conflicts across methods in either order`() {
        val read = Endpoint(GET, "repos" / Path.string("owner") / Path.int("id"), noContent())
        val remove = Endpoint(DELETE, "repos" / Path.string("owner") / Path.string("name"), noContent())
        val other = Endpoint(GET, "repos/latest", noContent())
        for (operations in listOf(listOf(read, other, remove), listOf(remove, other, read))) {
            val failure = assertFailsWith<IllegalArgumentException> { openApi(info, operations) }
            assertContains(failure.message.orEmpty(), "/repos/{owner}/{id}")
            assertContains(failure.message.orEmpty(), "/repos/{owner}/{name}")
        }
    }

    @Test
    fun `a capture name may contain punctuation and Unicode including a slash`() {
        // OpenAPI 3.2, 4.8.2. The grammar for a name differs from that for its value.
        val name = "page-type/記事? #"
        val read = Endpoint(GET, "pages" / Path.string(name), noContent())
        val paths = Json.parseToJsonElement(openApiJson(info, [read])).jsonObject.getValue("paths").jsonObject
        assertCaptures(paths.getValue("/pages/{$name}").jsonObject.getValue("get").jsonObject, name)
        val other = Endpoint(POST, "pages" / Path.string("id"), noContent())
        assertFailsWith<IllegalArgumentException> { openApi(info, [read, other]) }
    }

    @Test
    fun `empty names and embedded braces are invalid even in later captures`() {
        for (name in listOf("", "a{b", "a}b", "a}/{b")) {
            // `Capture` refuses the name already (OpenAPI 3.2, 4.8.2), before an endpoint or a document holds it.
            val failure = assertFailsWith<IllegalArgumentException> { Endpoint(GET, "users" / Path.int("id") / Path.string(name), noContent()) }
            assertContains(failure.message.orEmpty(), "`$name`")
        }
    }
}
