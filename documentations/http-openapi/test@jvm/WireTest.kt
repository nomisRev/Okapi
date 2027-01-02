@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.openapi

import http.*
import http.Method.GET
import http.Method.POST
import http.jsonschema.Direction
import http.jsonschema.Draft
import http.jsonschema.jsonSchema
import http.openapi.CompositionTest.*
import http.openapi.JsonConfigurationTest.*
import http.openapi.JsonConfigurationTest.User as Account
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import kotlinx.serialization.modules.*
import java.io.File
import kotlin.test.*

class WireTest {
    @Serializable @JsonClassDiscriminator("via")
    sealed interface Source {
        @Serializable @SerialName("card") data class Card(val number: String) : Source
        @Serializable @SerialName("bank") data class Bank(val iban: String) : Source
    }
    class Content(val exclusive: Boolean) : JsonContentPolymorphicSerializer<Source>(Source::class) {
        override fun selectDeserializer(element: JsonElement): DeserializationStrategy<Source> {
            val fields = element.jsonObject
            if (exclusive && "iban" in fields && "number" in fields) throw SerializationException("ambiguous")
            return if ("iban" in fields) Source.Bank.serializer() else Source.Card.serializer()
        }
    }

    interface Identified { val id: Int }
    interface Named { val name: String }
    @Serializable data class User(override val id: Int, override val name: String) : Identified, Named
    @Serializable data class Flat(val id: Int, val name: String)
    @Serializable open class Entity(val id: Int)
    @Serializable class Employee : Entity {
        val name: String
        constructor(id: Int, name: String) : super(id) { this.name = name }
    }
    @Serializable data class Defaults(val firstName: String, val second: String?, val last: String? = "value")
    interface Message
    @Serializable @SerialName("sms") data class Sms(val text: String) : Message
    @Serializable data class Envelope(@Polymorphic val message: Message, @Contextual val sender: User)

    @Test fun `an event name is independent of the discriminator in multiline JSON data`() = runTest {
        val format = Format(MediaType.Application.Json, Json { prettyPrint = true })
        val updates: List<ServerSentEvent<Source>> = [
            ServerSentEvent(Source.Card("42"), event = "updated", id = "α", retryMillis = 0),
            ServerSentEvent(Source.Bank("BE")),
            ServerSentEvent(Source.Bank("NL"), event = "updated", id = ""),
        ]
        val feed = Endpoint(GET, "feed", ok(format.serverSentEvents<Source>()))
            .responseExample(exampleFlow(updates))
        val server = routes(feed.server { updates.asFlow() })
        val response = server(Request(GET, ["feed"]))
        assertEquals(Status.Ok, response.status)
        val wire = response.body.decodeToString()
        assertContains(wire, "data: {\ndata: ")
        val document = openApi(ApiInfo("Events", "1"), [feed])
        val content = document.at("paths", "/feed", "get", "responses", "200", "content")
        assertEquals(JsonPrimitive(wire), content.at("text/event-stream", "examples", "default")["serializedValue"])
        val item = content.at("text/event-stream", "itemSchema")
        assertFalse("oneOf" in item)
        val ref = item.at("properties", "data", "contentSchema").getValue("\$ref").jsonPrimitive.content
        val source = document.at("components", "schemas", ref.substringAfterLast('/'))
        assertEquals(JsonPrimitive("via"), source.at("discriminator")["propertyName"])
        assertEquals(2, source.getValue("oneOf").jsonArray.size)
        System.getenv("OPENAPI_CONFORMANCE_DIR")?.let { dir ->
            File(dir, "events.json").writeText(document.toString())
            File(dir, "feed.sse").writeText(wire)
        }
    }

    @Test fun `the server reads and writes the examples in the conformance document`() = runTest {
        val operations = mutableListOf<Operation>()
        val requests = mutableMapOf<String, JsonElement>()
        val data = mutableMapOf<String, JsonElement>()
        val rejected = mutableMapOf<String, JsonElement>()
        val payloads = mutableMapOf<String, Doc>()
        suspend fun <T> exchange(key: String, body: Body<T>, request: Request, invalid: List<String> = []) {
            val endpoint = Endpoint(POST, key, ok(body)) { body }
            operations += endpoint
            payloads[key] = body.docs.single()
            requests[key] = Json.parseToJsonElement(request.body.decodeToString())
            val server = routes(endpoint.server { it })
            val response = server(request)
            assertEquals(Status.Ok, response.status, key)
            data[key] = Json.parseToJsonElement(response.body.decodeToString())
            for (bad in invalid) {
                val failed = server(Request(POST, [key], body = http.Content(bad)))
                assertEquals(Status.BadRequest, failed.status, "$key accepted $bad")
            }
            if (invalid.isNotEmpty()) rejected[key] = JsonArray(invalid.map(Json::parseToJsonElement))
        }
        suspend fun <T> sample(key: String, body: Body<T>, value: T, input: Body<T> = body) {
            exchange(key, body, Endpoint(POST, key, case(Status.NoContent)) { input }.encode(value))
        }
        suspend fun <T> raw(key: String, body: Body<T>, input: String, invalid: List<String> = []) {
            exchange(key, body, Request(POST, [key], body = http.Content(input)), invalid)
        }
        val card = Source.Card("42")
        for ([key, codec] in mapOf(
            "default" to Json,
            "custom" to Json { classDiscriminator = "method" },
            "array" to Json { useArrayPolymorphism = true },
            "all" to Json { classDiscriminatorMode = ClassDiscriminatorMode.ALL_JSON_OBJECTS },
            "untagged" to Json { classDiscriminatorMode = ClassDiscriminatorMode.NONE },
        )) {
            val format = Format(MediaType.Application.Json, codec)
            // Discriminator mode affects encoding only. Send what the server's decoder reads.
            val input = if (key == "array") format else json
            sample(key, format<Source>(), card, input<Source>())
            sample(key + "Direct", format<Source.Card>(), card, input<Source.Card>())
            sample(key + "Bank", format<Source>(), Source.Bank("BE"), input<Source>())
        }
        sample("hierarchy", json<Employee>(), Employee(1, "Sam"))
        sample("flat", json<Flat>(), Flat(1, "Sam"))
        sample("mixins", json<User>(), User(1, "Sam"))
        sample("opaque", json(Content(false)), card)
        sample("element", json<JsonElement>(), JsonPrimitive(5))
        sample("object", json<JsonObject>(), buildJsonObject { put("n", 2) })
        sample("list", json<JsonArray>(), buildJsonArray { add(5); add(JsonNull) })
        sample("primitive", json<JsonPrimitive>(), JsonPrimitive(5))
        sample("null", json<JsonNull>(), JsonNull)
        val snake = Format(MediaType.Application.Json, Json { namingStrategy = JsonNamingStrategy.SnakeCase; explicitNulls = false })
        sample("snake", snake<Defaults>(), Defaults("Sam", null, null))
        sample("plain", json<Defaults>(), Defaults("Sam", null, null))
        val format = Format(MediaType.Application.Json, Json {
            serializersModule = SerializersModule {
                contextual(User.serializer())
                polymorphic(Message::class) { subclass(Sms::class) }
            }
        })
        sample("context", format<Envelope>(), Envelope(Sms("Hi"), User(1, "Sam")))
        val alias = """{"name":"Sam","state":"live"}"""
        raw("alias", json<Account>(), alias, ["""{"state":"live"}""", """{"name":"Sam","state":"bad"}"""])
        val canonical = Format(MediaType.Application.Json, Json { useAlternativeNames = false })
        raw("canonical", canonical<Account>(), """{"fullName":"Sam","state":"Active"}""", [alias])
        val insensitive = Format(MediaType.Application.Json, Json { decodeEnumsCaseInsensitive = true })
        raw("case", insensitive<State>(), "\"LiVe\"", ["\"miss\"", "\"Active!\""])
        val coerce = Format(MediaType.Application.Json, Json { coerceInputValues = true })
        raw("coerce", coerce<Task>(), """{"state":"Unknown","priority":null}""", ["""{"priority":{}}"""])
        raw("required", coerce<Maybe>(), """{"state":null}""", ["""{"state":"Unknown"}""", "{}"])
        val implicit = Format(MediaType.Application.Json, Json { coerceInputValues = true; explicitNulls = false })
        raw("implicit", implicit<Maybe>(), """{"state":"Unknown"}""")
        val defaults = Format(MediaType.Application.Json, Json { encodeDefaults = true; prettyPrint = true })
        raw("defaults", defaults<Task>(), "{}")
        val maps = Format(MediaType.Application.Json, Json { allowStructuredMapKeys = true })
        raw("structured", maps<Map<Key, String>>(), """[{"id":1},"Sam",{"id":2},"Lee"]""",
            ["{}", """[{"id":1}]""", """[{},"Sam"]""", """[{"id":1},{}]"""])
        raw("empty", maps<Map<Key, String>>(), "[]")
        raw("simple", maps<Map<Int, String>>(), """{"1":"Sam"}""", ["[]", """{"hello":"Sam"}"""])
        raw("enumKeys", maps<Map<State, String>>(), """{"live":"Sam"}""", ["""{"bad":"Sam"}"""])
        raw("nullableKeys", maps<Map<State?, String>>(), """{"Active":"Sam"}""",
            ["""{"bad":"Sam"}""", """{"null":"Sam"}"""])
        raw("nullableMap", maps<Wrapped>(), """{"map":null}""", ["""{"map":[{"id":1}]}"""])
        raw("disabledMap", json<Wrapped>(), """{"map":null}""", ["""{"map":{}}""", """{"map":[]}"""])
        raw("narrow", json<Narrow>(), """{"byte":-128,"letter":"α"}""",
            ["""{"byte":1000,"letter":"a"}""", """{"byte":0,"letter":"ab"}""", """{"byte":0,"letter":"🍎"}"""])
        sample("first", json<First>(), First(1))
        sample("second", json<Second>(), Second(2))
        val child = Json(CompositionTest.registered) { useArrayPolymorphism = true }
        sample("registeredChild", Format(MediaType.Application.Json, child)<Root>(), Child(5))
        val legacy = Format(MediaType.Application.Json, CompositionTest.fallback)
        raw("legacy", legacy<Event>(), """{"type":"legacy","text":"old"}""")

        val document = openApi(ApiInfo("Serializer conformance", "1"), operations)
        assertEquals(operations.size, document.at("paths").size)
        // scripts/test-openapi.sh gives the independent validator a fresh directory.
        System.getenv("OPENAPI_CONFORMANCE_DIR")?.let { dir ->
            File(dir, "openapi.json").writeText(document.toString())
            File(dir, "requests.json").writeText(JsonObject(requests).toString())
            File(dir, "wire.json").writeText(JsonObject(data).toString())
            File(dir, "rejected.json").writeText(JsonObject(rejected).toString())
            for (draft in Draft.entries) {
                val schemas = buildJsonObject {
                    for ([key, doc] in payloads) putJsonObject(key) {
                        put("request", jsonSchema(doc, Direction.Decode, draft = draft))
                        put("response", jsonSchema(doc, Direction.Encode, draft = draft))
                    }
                }
                File(dir, "$draft.json").writeText(schemas.toString())
            }
        }
    }
}
