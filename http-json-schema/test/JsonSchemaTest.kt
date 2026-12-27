@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.jsonschema

import http.*
import http.jsonschema.Direction.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import kotlin.test.*

class JsonSchemaTest {
    @Serializable private data class Node(val id: Int, val next: Node? = null)
    @Serializable @SerialName("other.Node") private data class Other(val name: String)
    @Serializable private sealed interface Message {
        @Serializable @SerialName("received") data class Received(@JsonNames("name") val fullName: String) : Message
        @Serializable @SerialName("sent") data class Sent(val id: Int) : Message
    }

    private fun JsonObject.at(name: String) = getValue(name).jsonObject

    @Test fun `recursive references are local to each standalone schema`() {
        val current = jsonSchema(Node.serializer(), Encode)
        assertEquals(JsonPrimitive("#/\$defs/Node"), current["\$ref"])
        val next = current.at("\$defs").at("Node").at("properties").at("next")
        assertEquals(current["\$ref"], next.getValue("oneOf").jsonArray.first().jsonObject["\$ref"])
        val legacy = jsonSchema(Node.serializer(), Encode, draft = Draft.Draft07)
        assertNull(legacy["\$ref"])
        val ref = legacy.getValue("allOf").jsonArray.single().jsonObject["\$ref"]
        assertEquals(JsonPrimitive("#/definitions/Node"), ref)
        val child = legacy.at("definitions").at("Node").at("properties").at("next")
        assertEquals(ref, child.getValue("oneOf").jsonArray.first().jsonObject["\$ref"])
    }

    @Test fun `one document reuses names and each snapshot owns its definitions`() {
        val registry = JsonSchemas(referenceTo = { "#/payloads/$it" })
        val ref = registry.describe(Node.serializer(), Decode)
        val first = registry.definitions()
        assertEquals(JsonPrimitive("#/payloads/Node"), ref["\$ref"])
        assertEquals(ref, registry.describe(Node.serializer(), Encode))
        assertEquals(JsonPrimitive("#/payloads/Node2"), registry.describe(Other.serializer(), Encode)["\$ref"])
        assertEquals(["Node"], first.keys.toList())
        assertEquals(["Node", "Node2"], registry.definitions().keys.toList())
        assertEquals(JsonPrimitive("#/\$defs/Node"), jsonSchema(Other.serializer(), Decode)["\$ref"])
    }

    @Test fun `draft seven places the required tag and aliases on the closed variant`() {
        val input = jsonSchema(Message.serializer(), Decode, draft = Draft.Draft07)
        val defs = input.at("definitions")
        val variant = defs.at("Message_received")
        assertNull(defs.at("Message")["discriminator"])
        assertEquals(JsonPrimitive(false), variant["additionalProperties"])
        assertEquals(JsonPrimitive("received"), variant.at("properties").at("type")["const"])
        assertContains(variant.at("properties"), "name")
        assertContains(variant.getValue("required").jsonArray, JsonPrimitive("type"))
        val output = jsonSchema(Message.serializer(), Encode, draft = Draft.Draft07)
        assertNull(output.at("definitions").at("Message_received").at("properties")["name"])
    }

    @Test fun `a host controls references and hints without changing the branch constraints`() {
        val registry = JsonSchemas(referenceTo = { "#/models/$it" }) { field, mapping ->
            put("tag", field)
            put("sent", mapping.getValue("sent"))
        }
        registry.describe(Message.serializer(), Encode)
        val definitions = registry.definitions()
        val message = definitions.at("Message")
        assertEquals(JsonPrimitive("type"), message["tag"])
        assertEquals(JsonPrimitive("#/models/Message_sent"), message["sent"])
        assertContains(message.getValue("oneOf").jsonArray.map { it.jsonObject["\$ref"] }, message["sent"])
        val parts = definitions.at("Message_sent").getValue("allOf").jsonArray
        assertEquals(JsonPrimitive("#/models/sent"), parts.first().jsonObject["\$ref"])
        assertEquals(JsonPrimitive("sent"), parts.last().jsonObject.at("properties").at("type")["const"])
        assertNull(jsonSchema(Message.serializer(), Encode).at("\$defs").at("Message")["tag"])
    }

    @Test fun `named fields share constraints and typed defaults`() {
        val count = Doc(In.Header, "count", "integer", false, schema = Schema.Primitive(Schema.Type.Integer),
            default = "12", constraints = [Constraint.Bounds(1, 25)])
        val tags = Doc(In.Header, "tags", "string", true, schema = Schema.Array(Schema.Primitive(Schema.Type.String)),
            constraints = [Constraint.Length(1, 5)], occurrences = Repetition(1, 3, true))
        val fields = JsonSchemas().describeFields([count, tags], Decode)
        val properties = fields.at("properties")
        assertEquals(JsonPrimitive(12), properties.at("count")["default"])
        assertEquals(JsonPrimitive(25), properties.at("count")["maximum"])
        assertEquals(JsonPrimitive(3), properties.at("tags")["maxItems"])
        assertEquals(JsonPrimitive(true), properties.at("tags")["uniqueItems"])
        assertEquals(JsonPrimitive(5), properties.at("tags").at("items")["maxLength"])
        assertEquals(JsonArray([JsonPrimitive("tags")]), fields["required"])
    }

    @Test fun `serializer and body references use the same definitions in both drafts`() {
        val alternate = MediaType("application/vnd.messages+json")
        val codec = Json { useArrayPolymorphism = true }
        val doc = (json or Format(alternate, codec))<Message>().docs.single()
        for (draft in Draft.entries) {
            val schemas = JsonSchemas(draft)
            val plain = schemas.describe(Message.serializer(), Encode)
            val array = schemas.describe(Message.serializer(), Encode, codec)
            assertNotEquals(plain, array)
            assertEquals(plain, schemas.describe(doc, Encode))
            assertEquals(array, schemas.describe(doc, Encode, alternate))
        }
    }

    @Test fun `each alternative intersects its own length with rules on the combined body`() {
        val doc = (text().length(5) or json<String>().length(max = 2)).length(1, 8).docs.single()
        for (draft in Draft.entries) {
            val plain = jsonSchema(doc, Decode, draft = draft)
            val encoded = jsonSchema(doc, Encode, MediaType.Application.Json, draft)
            assertEquals(JsonPrimitive(5), plain["minLength"])
            assertEquals(JsonPrimitive(8), plain["maxLength"])
            assertEquals(JsonPrimitive(1), encoded["minLength"])
            assertEquals(JsonPrimitive(2), encoded["maxLength"])
        }
    }

    @Test fun `a transformed query retains every pattern from before the transform`() {
        val query = Query.string("x").pattern("^a").pattern("b$").transform({ it.length }, { "ab" }).min(2)
        val schema = jsonSchema(query.docs.single(), Decode)
        assertNull(schema["minimum"])
        assertEquals([JsonPrimitive("^a"), JsonPrimitive("b$")],
            schema.getValue("allOf").jsonArray.map { it.jsonObject["pattern"] })
    }

    @Test fun `a stream item follows the active codec without its envelope`() {
        val codec = Json { useArrayPolymorphism = true }
        val format = Format(MediaType.Application.Json, codec)
        val doc = format.lines<Message>().items(min = 1).docs.single()
        for (draft in Draft.entries) {
            val item = jsonSchema(doc, Encode, draft = draft)
            assertFalse("itemSchema" in item)
            assertEquals(jsonSchema(Message.serializer(), Encode, codec, draft), item)
        }
    }
}
