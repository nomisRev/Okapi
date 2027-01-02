@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.openapi

import http.*
import http.Method.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import kotlin.test.*

internal fun JsonObject.bodySchema(request: Boolean = false): JsonObject {
    val operation = getValue("paths").jsonObject.values.single().jsonObject.values.single().jsonObject
    val part = if (request) operation.at("requestBody") else operation.at("responses", "200")
    return part.at("content", "application/json", "schema")
}

internal fun JsonObject.resolve(schema: JsonObject): JsonObject {
    val ref = schema["\$ref"] ?: return schema
    return at("components", "schemas", ref.jsonPrimitive.content.substringAfterLast('/'))
}

internal fun <A> document(body: Body<A>): JsonObject =
    openApi(ApiInfo("Round trip", "1"), [Endpoint(POST, "save", ok(body)) { body }])

class SerializerTest {
    @Serializable private sealed interface Empty
    @Serializable private data class Fields(val firstName: String, val second: String?, val last: String? = "value")
    @Serializable @JsonIgnoreUnknownKeys private data class Loose(val name: String)
    @Serializable private data class Tree(val child: Tree? = null, val raw: JsonElement? = null)

    @Test fun `raw JSON types describe their possible values without empty alternatives`() {
        assertTrue(document(json<JsonElement>()).bodySchema().isEmpty())
        assertTrue(document(json<JsonObject>()).bodySchema().at("additionalProperties").isEmpty())
        assertTrue(document(json<JsonArray>()).bodySchema().at("items").isEmpty())
        assertEquals(JsonPrimitive("null"), document(json<JsonNull>()).bodySchema()["type"])
        val types = document(json<JsonPrimitive?>()).bodySchema().getValue("type").jsonArray
        val expected: Set<String> = ["number", "string", "boolean", "null"]
        assertEquals(expected, types.map { it.jsonPrimitive.content }.toSet())
        val tree = document(json<Tree>())
        assertTrue(tree.resolve(tree.bodySchema()).at("properties", "raw").isEmpty())
    }

    @Test fun `opaque and empty hierarchies document the missing information`() {
        val content = object : JsonContentPolymorphicSerializer<Fields>(Fields::class) {
            override fun selectDeserializer(element: JsonElement) = Fields.serializer()
        }
        for (schema in [document(json(content)).bodySchema(), document(json<Empty>()).bodySchema()]) {
            assertEquals(["x-schema-warning"], schema.keys.toList())
        }
    }

    @Test fun `field names and omitted nulls agree on both sides of a call`() = runTest {
        val codec = Json { namingStrategy = JsonNamingStrategy.SnakeCase; explicitNulls = false }
        val body = Format(MediaType.Application.Json, codec)<Fields>()
        val endpoint = Endpoint(POST, "save", ok(body)) { body }
        val value = Fields("Sam", null)
        val wire = endpoint.encode(value)
        val response = routes(endpoint.server { it })(wire)
        assertEquals("""{"first_name":"Sam"}""", response.body.decodeToString())
        val doc = document(body)
        for (request in [true, false]) {
            val schema = doc.resolve(doc.bodySchema(request))
            assertEquals(["first_name", "second", "last"], schema.at("properties").keys.toList())
            assertEquals(JsonArray([JsonPrimitive("first_name")]), schema["required"])
        }
    }

    @Test fun `unknown fields follow codec and class settings`() {
        val loose = Format(MediaType.Application.Json, Json { ignoreUnknownKeys = true })
        val strict = document(json<Fields>())
        assertEquals(JsonPrimitive(false), strict.resolve(strict.bodySchema(true))["additionalProperties"])
        for (doc in [document(loose<Fields>()), document(json<Loose>())]) {
            assertNull(doc.resolve(doc.bodySchema(true))["additionalProperties"])
        }
    }
}
