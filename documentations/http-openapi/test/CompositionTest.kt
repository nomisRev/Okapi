@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.openapi

import http.*
import http.Method.GET
import http.jsonschema.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import kotlinx.serialization.modules.*
import kotlin.test.*

class CompositionTest {
    @Serializable @SerialName("same") internal data class First(val first: Int)
    @Serializable @SerialName("same") internal data class Second(val second: Int)
    @Serializable internal sealed interface Root
    @Serializable @SerialName("direct") internal data class Direct(val text: String) : Root
    @Serializable internal abstract class Intermediate : Root
    @Serializable @SerialName("child") internal data class Child(val n: Int) : Intermediate()
    @Serializable internal sealed interface Event
    @Serializable @SerialName("new") internal data class Notice(val text: String) : Event
    @Serializable internal data class Wrapped(val map: Map<JsonConfigurationTest.Key, Int>?)
    @Serializable internal data class Narrow(val byte: Byte, val letter: Char)
    @Serializable private data class Envelope(val root: Root)
    @Serializable private sealed interface Conflict {
        @Serializable data class Record(val type: String) : Conflict
    }

    internal companion object {
        val registered = Json {
            serializersModule = SerializersModule { polymorphic(Root::class) { subclass(Child::class) } }
        }
        val fallback = Json {
            serializersModule = SerializersModule {
                polymorphicDefaultDeserializer(Event::class) { Notice.serializer() }
            }
        }
    }

    @Test fun `the same serial name cannot hide a different record in either order`() {
        val first = Endpoint(GET, "first", ok(json<First>()))
        val second = Endpoint(GET, "second", ok(json<Second>()))
        for (operations in [[first, second], [second, first]]) {
            val doc = openApi(ApiInfo("Names", "1"), operations)
            for (field in ["first", "second"]) {
                val schema = doc.at("paths", "/$field", "get", "responses", "200", "content", "application/json", "schema")
                assertEquals([field], doc.resolve(schema).at("properties").keys.toList())
            }
        }
    }

    @Test fun `a field that conflicts with the discriminator produces a warning`() {
        assertContains(document(json<Conflict>()).bodySchema(), "x-schema-warning")
    }

    @Test fun `a sealed field inside a record sees the same registered alternatives`() {
        val doc = document(Format(MediaType.Application.Json, registered)<Envelope>())
        val root = doc.resolve(doc.resolve(doc.bodySchema()).at("properties", "root"))
        assertEquals(["child", "direct"], root.at("discriminator", "mapping").keys.sorted())
    }

    @Test fun `registered children of abstract sealed branches use their concrete tags`() {
        val array = Json(registered) { useArrayPolymorphism = true }
        assertEquals("""["child",{"n":5}]""", array.encodeToString<Root>(Child(5)))
        for (draft in Draft.entries) {
            val schema = jsonSchema(Root.serializer(), Direction.Encode, array, draft)
            val root = schema.at(draftDefinitions(draft), "Root")
            val tags = root.getValue("oneOf").jsonArray.map {
                val prefix = if (draft == Draft.Draft07) "items" else "prefixItems"
                it.jsonObject.getValue(prefix).jsonArray.first().jsonObject.getValue("const").jsonPrimitive.content
            }
            assertEquals(["child", "direct"], tags.sorted())
        }
        val doc = document(Format(MediaType.Application.Json, registered)<Root>())
        assertEquals(["child", "direct"], doc.resolve(doc.bodySchema()).at("discriminator", "mapping").keys.sorted())
    }

    private fun draftDefinitions(draft: Draft) = if (draft == Draft.Draft07) "definitions" else "\$defs"

    @Test fun `a sealed reader with a fallback can decode tags absent from the descriptor`() {
        assertEquals(Notice("old"), fallback.decodeFromString<Event>("""{"type":"legacy","text":"old"}"""))
        val doc = document(Format(MediaType.Application.Json, fallback)<Event>())
        assertContains(doc.bodySchema(true).getValue("x-schema-warning").jsonPrimitive.content, "dynamic")
        assertContains(doc.resolve(doc.bodySchema()).at("discriminator", "mapping"), "new")
    }

    @Test fun `the singleton exclusion on a nullable structured map only applies to arrays`() {
        val format = Format(MediaType.Application.Json, Json { allowStructuredMapKeys = true })
        val doc = document(format<Wrapped>())
        val map = doc.resolve(doc.bodySchema()).at("properties", "map")
        assertContains(map.getValue("type").jsonArray, JsonPrimitive("null"))
        assertEquals(JsonPrimitive("array"), map.at("not")["type"])
    }

    @Test fun `integer map keys are numeric property names`() {
        val key = document(json<Map<Int, String>>()).bodySchema(true).at("propertyNames")
        val pattern = Regex(key.getValue("pattern").jsonPrimitive.content)
        assertTrue(pattern.matches("-32"))
        assertFalse(pattern.matches("hello"))
    }

    @Test fun `nullable enum keys still require a recognized name on input`() {
        val key = document(json<Map<JsonConfigurationTest.State?, String>>()).bodySchema(true).at("propertyNames")
        assertEquals(["Active", "Pending", "live"], key.getValue("enum").jsonArray.map { it.jsonPrimitive.content }.sorted())
    }

    @Test fun `byte bounds follow the serializer`() {
        val schema = document(json<Byte>()).bodySchema()
        assertEquals(JsonPrimitive(-128), schema["minimum"])
        assertEquals(JsonPrimitive(127), schema["maximum"])
    }

    @Test fun `a character occupies one UTF-16 code unit`() {
        val schema = document(json<Char>()).bodySchema()
        assertEquals(JsonPrimitive(1), schema["minLength"])
        assertEquals(JsonPrimitive(1), schema["maxLength"])
    }
}
