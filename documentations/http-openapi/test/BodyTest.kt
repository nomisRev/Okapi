package http.openapi

import http.*
import http.Method.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.json.*
import kotlin.jvm.JvmInline
import kotlin.test.*

internal fun JsonObject.at(vararg keys: String): JsonObject = keys.fold(this) { obj, key -> obj.getValue(key).jsonObject }

class BodyTest {
    @Serializable private enum class State { @SerialName("active") Active, Idle }
    @Serializable @JvmInline private value class Id(val value: Long)
    @Serializable private data class Node(val id: Id, val next: Node?, val names: List<String?>, val states: Map<String, State> = emptyMap())
    @Serializable @SerialName("other.Node") private data class Other(val text: String)
    @Serializable private sealed interface Reply {
        @Serializable @SerialName("found") data class Found(val id: Int) : Reply
        @Serializable @SerialName("missing") data object Missing : Reply
    }

    @Test
    fun `recursive references distinguish omission from null and avoid name collisions`() {
        val save = Endpoint(POST, "tree", ok(json<Node>()), case(Status.Conflict, json<Other>())) { json<Node>() }
        val document = openApi(ApiInfo("Tree", "1"), [save])
        val schemas = document.at("components", "schemas")
        assertEquals(["Node", "Node2"], schemas.keys)
        val node = schemas.at("Node")
        assertEquals(Json.parseToJsonElement("""["id","next","names"]"""), node["required"])
        val properties = node.at("properties")
        assertEquals(JsonPrimitive("int64"), properties.at("id")["format"])
        assertEquals(Json.parseToJsonElement("""["string","null"]"""), properties.at("names","items")["type"])
        assertEquals(Json.parseToJsonElement("""["active","Idle"]"""), properties.at("states","additionalProperties")["enum"])
        val ref = Json.parseToJsonElement("""{"${'$'}ref":"#/components/schemas/Node"}""")
        val branches = properties.at("next").getValue("oneOf").jsonArray
        assertEquals(ref, branches.first())
        assertEquals(JsonPrimitive("null"), branches.last().jsonObject["type"])
        val operation = document.at("paths", "/tree", "post")
        assertEquals(ref, operation.at("requestBody","content","application/json","schema"))
        assertEquals(ref, operation.at("responses","200","content","application/json","schema"))
        assertEquals(JsonPrimitive("#/components/schemas/Node2"), operation.at("responses","409","content","application/json","schema")["\$ref"])
    }

    @Test
    fun `encoded JSON includes required nullable fields and omits defaults`() = runTest {
        val save = Endpoint(POST, "tree", case(Status.NoContent)) { json<Node>() }
        val value = Node(Id(1), null, ["root", null])
        val encoded = Json.parseToJsonElement(save.encode(value).body.decodeToString()).jsonObject
        val node = openApi(ApiInfo("Tree", "1"), [save]).at("components", "schemas", "Node")
        assertEquals(node.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet(), encoded.keys)
        assertEquals(JsonNull, encoded["next"])
        assertEquals(JsonPrimitive(1), encoded["id"])
        val states = save.encode(value.copy(states = mapOf("a" to State.Active))).body.decodeToString()
        val state = Json.parseToJsonElement(states).jsonObject.at("states").getValue("a")
        assertContains(node.at("properties", "states", "additionalProperties").getValue("enum").jsonArray, state)
    }

    @Test
    fun `sealed variants use the discriminator that the format actually writes`() {
        val codec = Json { classDiscriminator = "kind" }
        val format = Format(MediaType.Application.Json, codec)
        val read = Endpoint(GET, "reply", ok(format<Reply>()))
        val schemas = openApi(ApiInfo("Test","1"), [read]).at("components", "schemas")
        val union = schemas.at("Reply")
        assertEquals(JsonPrimitive("kind"), union.at("discriminator")["propertyName"])
        val mapping = union.at("discriminator","mapping")
        val tags = union.getValue("oneOf").jsonArray.map { variant ->
            val ref = variant.jsonObject.getValue("\$ref").jsonPrimitive
            val all = schemas.at(ref.content.substringAfterLast('/')).getValue("allOf").jsonArray
            val tag = all.last().jsonObject.at("properties","kind").getValue("const").jsonPrimitive
            assertEquals(ref, mapping[tag.content])
            tag
        }
        val values = [Reply.Found(2), Reply.Missing]
        assertEquals(values.map { codec.encodeToJsonElement<Reply>(it).jsonObject.getValue("kind") }.toSet(), tags.toSet())
        assertFalse("kind" in schemas.at("found","properties"))
    }

    @Test
    fun `each media type uses its own discriminator`() {
        val alternate = Format(MediaType("application/vnd.reply+json"), Json { classDiscriminator = "kind" })
        val read = Endpoint(GET, "reply", ok((json or alternate)<Reply>()))
        val document = openApi(ApiInfo("Test", "1"), [read])
        val content = document.at("paths", "/reply", "get", "responses", "200", "content")
        for ([media, field] in mapOf("application/json" to "type", "application/vnd.reply+json" to "kind")) {
            val ref = content.at(media, "schema").getValue("\$ref").jsonPrimitive.content
            val schema = document.at("components", "schemas", ref.substringAfterLast('/'))
            assertEquals(JsonPrimitive(field), schema.at("discriminator")["propertyName"])
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun `multiple media types share schemas and response headers stay with the case`() {
        val wire = json or Format(MediaType.Application.Cbor, Cbor)
        val created = created(Parts.Pair(Header.string("Location"), wire<Other>())).description("Saved")
        val save = Endpoint(POST, "tree", created) { wire<Other>().description("Tree").limit(2048).optional() }
        val operation = operationOf(save)
        val request = operation.at("requestBody")
        assertEquals(JsonPrimitive(false), request["required"])
        assertEquals(JsonPrimitive("Tree"), request["description"])
        val response = operation.at("responses","201")
        assertEquals(JsonPrimitive("Saved"), response["description"])
        assertEquals(JsonPrimitive("string"), response.at("headers","Location","schema")["type"])
        assertEquals(["application/json","application/cbor"], request.at("content").keys)
        assertEquals(request["content"], response["content"])
        assertEquals(request.at("content","application/json"), request.at("content","application/cbor"))

        // A null nested record is an empty map on the CBOR wire.
        val tree = operationOf(Endpoint(POST, "tree", ok(wire<Node>())) { wire<Node>() })
        val input = tree.at("requestBody", "content")
        val output = tree.at("responses", "200", "content")
        assertEquals(input["application/json"], output["application/json"])
        assertNotEquals(input["application/cbor"], output["application/cbor"])
        assertNotEquals(output["application/json"], output["application/cbor"])

        val map = operationOf(Endpoint(GET, "map", ok(wire<Map<Other, String>>())))
            .at("responses", "200", "content")
        assertContains(map.at("application/json", "schema"), "not")
        assertFalse("not" in map.at("application/cbor", "schema"))
    }

    @Test
    fun `raw bytes and streams of lines and events have different representations`() {
        val lines = Endpoint(POST, "lines", ok(json.lines<Int>().items(min = 1))) { stream() }
        val op = operationOf(lines)
        assertEquals(JsonPrimitive("binary"), op.at("requestBody","content","application/octet-stream","schema")["format"])
        val framed = op.at("responses","200","content").values.single().jsonObject
        assertEquals(JsonPrimitive("integer"), framed.at("itemSchema")["type"])
        assertEquals(JsonPrimitive(1), framed.at("schema")["minItems"])
        val events = operationOf(Endpoint(GET, "events", ok(json.events<String>())))
        val fields = events.at("responses","200","content","text/event-stream","itemSchema","properties")
        assertEquals(["data"], fields.keys.toList())
        val data = fields.at("data")
        assertEquals(JsonPrimitive("application/json"), data["contentMediaType"])
        assertEquals(JsonPrimitive("string"), data.at("contentSchema")["type"])
    }

    @Test
    fun `server sent events expose optional metadata beside the encoded data in both directions`() {
        val stream = json.serverSentEvents<Int>().items(min = 1)
        val op = operationOf(Endpoint(POST, "events", ok(stream)) { stream })
        val request = op.at("requestBody", "content", "text/event-stream")
        val response = op.at("responses", "200", "content", "text/event-stream")
        for (media in [request, response]) {
            assertEquals(JsonPrimitive(1), media.at("schema")["minItems"])
            val item = media.at("itemSchema")
            assertEquals(JsonArray([JsonPrimitive("data")]), item["required"])
            val fields = item.at("properties")
            assertEquals(JsonPrimitive("integer"), fields.at("data", "contentSchema")["type"])
            assertEquals(JsonPrimitive("string"), fields.at("event")["type"])
            assertEquals(JsonPrimitive("string"), fields.at("id")["type"])
            assertEquals(JsonPrimitive("integer"), fields.at("retry")["type"])
            assertEquals(JsonPrimitive(0), fields.at("retry")["minimum"])
        }
    }

    @Test
    fun `URL encoded forms and multipart files keep field counts and defaults`() {
        val fields = form(Parts.Pair(Field.string("name"), Field.int("copies").default(2)))
        val send = operationOf(Endpoint(POST, "copy", case(Status.NoContent)) { fields })
        val form = send.at("requestBody","content","application/x-www-form-urlencoded","schema")
        assertEquals(Json.parseToJsonElement("""["name"]"""), form["required"])
        assertEquals(JsonPrimitive(2), form.at("properties","copies")["default"])
        val upload = operationOf(Endpoint(POST, "upload", case(Status.NoContent)) { multipart(Field.file("photos").list(1, 3)) })
        val photos = upload.at("requestBody","content","multipart/form-data","schema","properties","photos")
        assertEquals(JsonPrimitive(3), photos["maxItems"])
        assertEquals(JsonPrimitive("binary"), photos.at("items")["format"])
    }

    @OptIn(GeneratedApi::class)
    @Test
    fun `an upload read as a record and one read as a stream have the same schema`() {
        val whole = multipart(Parts.Triple(
            Field.string("title").length(max = 80),
            Field.int("copies").range(1..10).nullable(),
            Field.file("file").list(min = 1, max = 3),
        ))
        // What the generated `Cases.TheType(…)` calls.
        val sections = SectionCases<Any>([
            Section.string("title").length(max = 80).readAs { it },
            Section.int("copies").range(1..10).maybe().readAs { it },
            Section.file("file").occurs(min = 1, max = 3).readAs { it },
        ]) { error("not written") }
        fun schema(body: Part<*, InRequest>) =
            operationOf(Endpoint(POST, "upload", case(Status.NoContent)) { body }).at("requestBody", "content", "multipart/form-data", "schema")
        val schema = schema(whole)
        assertEquals(schema, schema(multipartStream(sections)))
        assertEquals(Json.parseToJsonElement("""["title","file"]"""), schema["required"])
        val properties = schema.at("properties")
        assertEquals(JsonPrimitive(80), properties.at("title")["maxLength"])
        assertEquals(JsonPrimitive(10), properties.at("copies")["maximum"])
        // OpenAPI 3.2, 4.15.4.5: files under one name are an array under one property.
        assertEquals(JsonPrimitive("array"), properties.at("file")["type"])
        assertEquals([JsonPrimitive(1), JsonPrimitive(3)], [properties.at("file")["minItems"], properties.at("file")["maxItems"]])
    }
}
