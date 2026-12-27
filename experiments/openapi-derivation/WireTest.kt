@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package http.openapi
import http.*
import http.Method.POST
import http.openapi.DerivationTest.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import kotlinx.serialization.modules.*
import java.io.File
import kotlin.test.Test

class WireTest {
    private val dir = File("PROBE_OUTPUT")
    @Test fun collect() = runTest {
        val operations = mutableListOf<Operation>()
        val requests = mutableMapOf<String, JsonElement>()
        val data = mutableMapOf<String, JsonElement>()
        suspend fun <T> sample(key: String, body: Body<T>, value: T, input: Body<T> = body) {
            val endpoint = Endpoint(POST, key, ok(body)) { body }
            operations += endpoint
            val request = Endpoint(POST, key, noContent()) { input }.encode(value)
            requests[key] = Json.parseToJsonElement(request.body.decodeToString())
            val response = routes(endpoint.server { it })(request)
            check(response.status == Status.Ok) { "$key returned ${response.status}" }
            data[key] = Json.parseToJsonElement(response.body.decodeToString())
        }
        val card = Source.Card("42")
        for ([key,codec] in mapOf(
            "default" to Json,
            "custom" to Json { classDiscriminator = "method" },
            "array" to Json { useArrayPolymorphism = true },
            "all" to Json { classDiscriminatorMode = ClassDiscriminatorMode.ALL_JSON_OBJECTS },
            "untagged" to Json { classDiscriminatorMode = ClassDiscriminatorMode.NONE },
        )) {
            val format = Format(MediaType.Application.Json,codec)
            // Discriminator mode affects encoding only. Send what the server's decoder reads.
            val input = if (key == "array") format else json
            sample(key, format<Source>(), card, input<Source>())
            sample(key+"Direct",format<Source.Card>(),card, input<Source.Card>())
            sample(key+"Bank",format<Source>(),Source.Bank("BE"), input<Source>())
        }
        sample("hierarchy",json<Employee>(),Employee(1,"Sam"))
        sample("flat",json<Flat>(),Flat(1,"Sam"))
        sample("mixins",json<User>(),User(1,"Sam"))
        sample("opaque",json(DerivationTest.Content(false)),card)
        sample("element",json<JsonElement>(),JsonPrimitive(5))
        sample("object",json<JsonObject>(),buildJsonObject { put("n",2) })
        sample("list",json<JsonArray>(),buildJsonArray { add(5); add(JsonNull) })
        sample("primitive",json<JsonPrimitive>(),JsonPrimitive(5))
        sample("null",json<JsonNull>(),JsonNull)
        val snake = Format(MediaType.Application.Json,Json { namingStrategy = JsonNamingStrategy.SnakeCase; explicitNulls = false })
        sample("snake",snake<Defaults>(),Defaults("Sam",null,null))
        sample("plain",json<Defaults>(),Defaults("Sam",null,null))
        val format = Format(MediaType.Application.Json,Json {
            serializersModule = SerializersModule {
                contextual(User.serializer())
                polymorphic(Message::class) { subclass(Sms::class) }
            }
        })
        sample("context",format<Envelope>(),Envelope(Sms("Hi"),User(1,"Sam")))
        File(dir,"openapi.json").writeText(openApiJson(ApiInfo("Serializer probes","1"), operations))
        File(dir,"requests.json").writeText(JsonObject(requests).toString())
        File(dir,"wire.json").writeText(JsonObject(data).toString())
    }
}
