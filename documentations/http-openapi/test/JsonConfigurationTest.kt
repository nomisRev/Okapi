@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.openapi

import http.*
import http.Method.POST
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import kotlin.test.*

class JsonConfigurationTest {
    @Serializable internal enum class State { @JsonNames("live") Active, Pending }
    @Serializable internal data class User(@JsonNames("name") val fullName: String, val state: State)
    @Serializable internal data class Task(val state: State = State.Active, val priority: Int = 0)
    @Serializable internal data class Maybe(val state: State?)
    @Serializable internal data class Key(val id: Int)
    @Serializable private data class Node(val user: User, val next: Node? = null)
    @Serializable private enum class Symbol { @SerialName("A+B.") Plus, @SerialName("a|b") Pipe }
    @Serializable private enum class City { Zürich }

    private suspend fun <T> echo(body: Body<T>, input: String): Response {
        val call = Endpoint(POST, "save", ok(body)) { body }
        return routes(call.server { it })(Request(POST, ["save"], body = Content(input)))
    }

    @Test fun `aliases on nested properties and enum constants only affect reads`() = runTest {
        val body = json<Node>()
        val doc = document(body)
        fun user(request: Boolean) = doc.resolve(doc.resolve(doc.bodySchema(request)).at("properties", "user"))
        val request = user(true)
        assertEquals(request.at("properties", "fullName"), request.at("properties", "name"))
        assertContains(request.at("properties", "state").getValue("enum").jsonArray, JsonPrimitive("live"))
        assertFalse("name" in user(false).at("properties"))
        assertFalse(JsonPrimitive("live") in user(false).at("properties", "state").getValue("enum").jsonArray)
        val input = """{"user":{"name":"Sam","state":"live"}}"""
        assertEquals("""{"user":{"fullName":"Sam","state":"Active"}}""", echo(body, input).body.decodeToString())
        val strict = Format(MediaType.Application.Json, Json { useAlternativeNames = false })<Node>()
        assertEquals(Status.BadRequest, echo(strict, input).status)
        val closed = document(strict)
        assertEquals(closed.bodySchema(), closed.bodySchema(true))
    }

    @Test fun `a naming strategy transforms the canonical field and keeps aliases literal`() = runTest {
        val codec = Json { namingStrategy = JsonNamingStrategy.SnakeCase; useAlternativeNames = false }
        val body = Format(MediaType.Application.Json, codec)<User>()
        val doc = document(body)
        val request = doc.resolve(doc.bodySchema(true)).at("properties")
        assertContains(request, "full_name")
        assertContains(request, "name")
        assertFalse("fullName" in request)
        val input = """{"name":"Sam","state":"Active"}"""
        assertEquals("""{"full_name":"Sam","state":"Active"}""", echo(body, input).body.decodeToString())
        assertEquals(Status.BadRequest, echo(body, """{"name":"Sam","state":"live"}""").status)
    }

    @Test fun `coercion applies to defaulted properties and leaves required enum values strict`() = runTest {
        val format = Format(MediaType.Application.Json, Json { coerceInputValues = true })
        val doc = document(format<Task>())
        val read = doc.resolve(doc.bodySchema(true)).at("properties")
        assertNull(read.at("state")["enum"])
        assertContains(read.at("priority").getValue("type").jsonArray, JsonPrimitive("null"))
        assertContains(doc.resolve(doc.bodySchema()).at("properties", "state"), "enum")
        val unknown = """{"state":"Unknown","priority":null}"""
        assertEquals("{}", echo(format<Task>(), unknown).body.decodeToString())
        val maybe = document(format<Maybe>())
        assertContains(maybe.resolve(maybe.bodySchema(true)).at("properties", "state"), "oneOf")
        assertEquals(Status.BadRequest, echo(format<Maybe>(), """{"state":"Unknown"}""").status)
    }

    @Test fun `implicit null can receive an unknown enum and is omitted on write`() = runTest {
        val codec = Json { coerceInputValues = true; explicitNulls = false }
        val body = Format(MediaType.Application.Json, codec)<Maybe>()
        val doc = document(body)
        val read = doc.resolve(doc.bodySchema(true)).at("properties", "state")
        assertEquals(JsonArray([JsonPrimitive("string"), JsonPrimitive("null")]), read["type"])
        assertContains(doc.resolve(doc.bodySchema()).at("properties", "state"), "enum")
        assertEquals("{}", echo(body, """{"state":"Unknown"}""").body.decodeToString())
    }

    @Test fun `case insensitive enums accept mixed case aliases only on input`() = runTest {
        val format = Format(MediaType.Application.Json, Json { decodeEnumsCaseInsensitive = true })
        val doc = document(format<State>())
        val pattern = Regex(doc.bodySchema(true).getValue("pattern").jsonPrimitive.content)
        assertTrue(pattern.matches("LiVe"))
        assertTrue(pattern.matches("pENDING"))
        assertFalse(pattern.matches("missing"))
        assertNull(doc.bodySchema()["pattern"])
        assertEquals("\"Active\"", echo(format<State>(), "\"LiVe\"").body.decodeToString())
    }

    @Test fun `case insensitive names quote punctuation and disclose Unicode limitations`() {
        val format = Format(MediaType.Application.Json, Json { decodeEnumsCaseInsensitive = true })
        val pattern = Regex(document(format<Symbol>()).bodySchema(true).getValue("pattern").jsonPrimitive.content)
        assertTrue(pattern.matches("a+b."))
        assertTrue(pattern.matches("A|b"))
        assertFalse(pattern.matches("AAAB!"))
        assertFalse(pattern.matches("a"))
        val city = document(format<City>())
        assertContains(city.bodySchema(true), "x-schema-warning")
        assertContains(city.bodySchema(), "enum")
    }

    @Test fun `a structured map with no JSON representation rejects every non-null value`() = runTest {
        val body = json<Map<Key, String>>()
        for (input in ["{}", "[]", "null"]) assertEquals(Status.BadRequest, echo(body, input).status)
        assertFailsWith<SerializationException> { Json.encodeToString<Map<Key, String>>(emptyMap()) }
        val doc = document(body)
        for (request in [true, false]) {
            assertContains(doc.bodySchema(request), "x-schema-warning")
            assertEquals(JsonObject(emptyMap()), doc.bodySchema(request)["not"])
        }
    }

    @Test fun `only maps with structured keys use alternating keys and values`() = runTest {
        val format = Format(MediaType.Application.Json, Json { allowStructuredMapKeys = true })
        val body = format<Map<Key, String>>()
        val doc = document(body)
        val schema = doc.bodySchema()
        assertEquals(JsonPrimitive("array"), schema["type"])
        assertEquals(doc.bodySchema(true), schema)
        assertContains(schema, "x-schema-warning")
        val wire = """[{"id":1},"Sam",{"id":2},"Lee"]"""
        assertEquals(wire, echo(body, wire).body.decodeToString())
        assertEquals(JsonPrimitive("object"), document(format<Map<Int, String>>()).bodySchema()["type"])
    }
}
