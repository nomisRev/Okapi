@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.openapi

import http.*
import http.Method.POST
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import kotlin.test.*

class PolymorphismTest {
    @Serializable @JsonClassDiscriminator("via")
    private sealed interface Source {
        @Serializable @SerialName("card") data class Card(val id: String) : Source
        @Serializable @SerialName("bank") data class Bank(val id: String) : Source
    }

    @Serializable private sealed interface Tree {
        @Serializable @SerialName("branch") data class Branch(val child: Tree) : Tree
        @Serializable @SerialName("leaf") data class Leaf(val source: Source) : Tree
    }

    @Serializable private sealed interface StatusValue {
        @Serializable @SerialName("state") enum class State : StatusValue { Active }
    }

    @Test fun `a scalar cannot carry an object discriminator but fits an array payload`() {
        val tagged = document(json<StatusValue>())
        assertContains(tagged.bodySchema(), "x-schema-warning")
        val format = Format(MediaType.Application.Json, Json { useArrayPolymorphism = true })
        val array = document(format<StatusValue>())
        val branch = array.resolve(array.bodySchema()).getValue("oneOf").jsonArray.single().jsonObject
        val payload = branch.getValue("prefixItems").jsonArray.last().jsonObject
        assertEquals(JsonArray([JsonPrimitive("Active")]), payload["enum"])
    }

    @Test fun `a local tag wins inside a recursive hierarchy without changing other tags`() = runTest {
        val format = Format(MediaType.Application.Json, Json { classDiscriminator = "node" })
        val tree = format<Tree>()
        val doc = document(tree)
        val root = doc.resolve(doc.bodySchema())
        assertEquals(JsonPrimitive("node"), root.at("discriminator")["propertyName"])
        val source = doc.at("components", "schemas", "Source")
        assertEquals(JsonPrimitive("via"), source.at("discriminator")["propertyName"])
        for (ref in source.getValue("oneOf").jsonArray) {
            val variant = doc.resolve(ref.jsonObject)
            assertEquals(JsonPrimitive(false), variant["unevaluatedProperties"])
            val parts = variant.getValue("allOf").jsonArray
            assertNull(doc.resolve(parts.first().jsonObject)["additionalProperties"])
            val tag = parts.last().jsonObject.at("properties", "via").getValue("const").jsonPrimitive.content
            assertEquals(ref.jsonObject["\$ref"], source.at("discriminator", "mapping")[tag])
        }
        val call = Endpoint(POST, "tree", ok(tree)) { tree }
        val server = routes(call.server { it })
        val value = Tree.Branch(Tree.Leaf(Source.Card("42")))
        val response = server(call.encode(value))
        assertEquals("""{"node":"branch","child":{"node":"leaf","source":{"via":"card","id":"42"}}}""", response.body.decodeToString())
    }

    @Test fun `array polymorphism uses a fixed tag and payload pair`() = runTest {
        val format = Format(MediaType.Application.Json, Json { useArrayPolymorphism = true })
        val body = format<Source>()
        val doc = document(body)
        val schema = doc.resolve(doc.bodySchema(true))
        assertEquals(doc.bodySchema(), doc.bodySchema(true))
        assertNull(schema["discriminator"])
        val branches = schema.getValue("oneOf").jsonArray.map { it.jsonObject }
        val tags = branches.map { branch ->
            assertEquals(JsonPrimitive(2), branch["minItems"])
            assertEquals(JsonPrimitive(2), branch["maxItems"])
            val items = branch.getValue("prefixItems").jsonArray
            assertEquals(2, items.size)
            assertContains(doc.resolve(items.last().jsonObject).at("properties"), "id")
            items.first().jsonObject.getValue("const").jsonPrimitive.content
        }
        assertEquals(["bank", "card"], tags.sorted())
        val call = Endpoint(POST, "source", ok(body)) { body }
        val response = routes(call.server { it })(call.encode(Source.Bank("42")))
        assertEquals("""["bank",{"id":"42"}]""", response.body.decodeToString())
    }

    @Test fun `untagged outputs can overlap while decoding requires the discriminator`() = runTest {
        val format = Format(MediaType.Application.Json, Json { classDiscriminatorMode = ClassDiscriminatorMode.NONE })
        val body = format<Source>()
        val doc = document(body)
        val request = doc.resolve(doc.bodySchema(true))
        val response = doc.resolve(doc.bodySchema())
        assertEquals(JsonPrimitive("via"), request.at("discriminator")["propertyName"])
        assertEquals(2, response.getValue("anyOf").jsonArray.size)
        assertContains(response, "x-schema-warning")
        assertNull(response["discriminator"])
        val call = Endpoint(POST, "source", ok(body)) { body }
        val server = routes(call.server { it })
        val accepted = server(Request(POST, ["source"], body = Content("""{"via":"card","id":"42"}""")))
        assertEquals("""{"id":"42"}""", accepted.body.decodeToString())
        assertEquals(Status.BadRequest, server(call.encode(Source.Card("42"))).status)
    }

    @Test fun `tagging every object affects only the encoder of a directly declared subtype`() {
        val format = Format(MediaType.Application.Json, Json { classDiscriminatorMode = ClassDiscriminatorMode.ALL_JSON_OBJECTS })
        val doc = document(format<Source.Card>())
        assertNull(doc.resolve(doc.bodySchema(true)).at("properties")["via"])
        assertEquals(JsonPrimitive("card"), doc.resolve(doc.bodySchema()).at("properties", "via")["const"])
    }
}
