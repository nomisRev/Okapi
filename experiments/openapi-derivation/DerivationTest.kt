@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package http.openapi

import http.Endpoint
import http.Method.GET
import http.ok
import http.json
import http.openapi.WireTest.*
import kotlinx.serialization.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*
import kotlinx.serialization.modules.*
import java.io.File
import kotlin.test.*

class DerivationTest {
    @Serializable data class NullDefault(val firstName: String, val second: String?, val last: String? = null)
    @Serializable @SerialName("email") data class Email(val address: String) : Message

    private fun fields(d: SerialDescriptor) = (0 until d.elementsCount).map { i ->
        val child = d.getElementDescriptor(i)
        "${d.getElementName(i)}=${child.serialName}${if (d.isElementOptional(i)) " default" else ""}"
    }
    private val dir = File("PROBE_OUTPUT")
    @Test fun evidence() {
        val result = buildString {
            val base = Source.serializer()
            val d = base.descriptor
            appendLine("Generated ${d.kind} ${fields(d)} variants ${fields(d.getElementDescriptor(1))}")
            appendLine("Annotation " + d.annotations.filterIsInstance<JsonClassDiscriminator>().single().discriminator)
            val card: Source = Source.Card("42")
            val codecs = mapOf(
                "standard" to Json,
                "global" to Json { classDiscriminator = "method" },
                "none" to Json { classDiscriminatorMode = ClassDiscriminatorMode.NONE },
                "array" to Json { useArrayPolymorphism = true },
                "all" to Json { classDiscriminatorMode = ClassDiscriminatorMode.ALL_JSON_OBJECTS },
            )
            for ([name, codec] in codecs) {
                val sent = codec.encodeToString(base,card)
                val returned = runCatching { codec.decodeFromString(base,sent) == card }.getOrDefault(false)
                appendLine("$name sealed $sent readBack=$returned direct=" + codec.encodeToString(Source.Card("42")))
            }
            val both = """{"number":"42","iban":"BE"}"""
            val loose = Json { ignoreUnknownKeys = true }
            val overlap = Content(false)
            val xor = Content(true)
            assertEquals(overlap.descriptor, xor.descriptor)
            assertEquals(0,overlap.descriptor.elementsCount)
            assertEquals(Source.Bank("BE"), loose.decodeFromString(overlap,both))
            assertFailsWith<SerializationException> { loose.decodeFromString(xor,both) }
            appendLine("Content descriptors equal, ${overlap.descriptor.kind}, ${fields(overlap.descriptor)}")
            appendLine("Both keys accepted by first, refused by second. Re-encode first: " +
                loose.encodeToString(overlap,loose.decodeFromString(overlap,both)))
            val generated = runCatching {
                openApi(ApiInfo("Test","1"),[Endpoint(GET,"source",ok(json(overlap)))])
                "success"
            }.getOrElse { it::class.simpleName + " " + it.message }
            appendLine("Current generator with content serializer $generated")
            val models = [User.serializer().descriptor, Flat.serializer().descriptor, Employee.serializer().descriptor]
            for (model in models) appendLine("${model.serialName} ${model.kind} ${fields(model)} class=${model.capturedKClass}")
            assertEquals(1,models.map(::fields).distinct().size)
            appendLine("Inherited wire " + Json.encodeToString(Employee(1,"Sam")))
            assertEquals(fields(Defaults.serializer().descriptor), fields(NullDefault.serializer().descriptor))
            val snake = Json { namingStrategy = JsonNamingStrategy.SnakeCase; explicitNulls = false }
            appendLine("Same fields ${fields(Defaults.serializer().descriptor)}")
            appendLine("Non-null default with null " + snake.encodeToString(Defaults("Sam",null,null)))
            appendLine("Value read back " + snake.decodeFromString<Defaults>(snake.encodeToString(Defaults("Sam",null,null))))
            val module = SerializersModule {
                contextual(User.serializer())
                polymorphic(Message::class) {
                    subclass(Sms::class)
                    defaultDeserializer { if (it == "email") Email.serializer() else null }
                }
            }
            val envelope = Envelope.serializer().descriptor
            val poly = envelope.getElementDescriptor(0)
            appendLine("Module open ${poly.kind} ${module.getPolymorphicDescriptors(poly).map { it.serialName }}")
            appendLine("Module contextual " + module.getContextualDescriptor(envelope.getElementDescriptor(1))?.serialName)
            val withModule = Json { serializersModule = module }
            val email = withModule.decodeFromString<Envelope>("""{"message":{"type":"email","address":"a"},"sender":{"id":1,"name":"Sam"}}""")
            assertEquals(Email("a"),email.message)
            appendLine("Default deserializer got " + email.message)
            val primitives = [JsonElement.serializer(),JsonNull.serializer(),JsonPrimitive.serializer(),JsonObject.serializer(),JsonArray.serializer()]
            for (s in primitives) appendLine("${s.descriptor.serialName} ${s.descriptor.kind} ${s.descriptor.elementsCount}")
        }
        File(dir,"evidence.txt").writeText(result)
    }
}
