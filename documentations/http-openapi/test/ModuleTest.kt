package http.openapi

import http.*
import kotlinx.serialization.*
import kotlinx.serialization.json.*
import kotlinx.serialization.modules.*
import kotlin.test.*

class ModuleTest {
    private interface Message
    @Serializable @SerialName("sms") private data class Sms(val text: String) : Message
    @Serializable @SerialName("email") private data class Email(val address: String) : Message
    @Serializable private data class Envelope(@Polymorphic val message: Message, @Contextual val sender: Sms)

    private fun envelope(module: SerializersModule): Body<Envelope> =
        Format(MediaType.Application.Json, Json { serializersModule = module })<Envelope>()

    private fun JsonObject.message(request: Boolean): JsonObject =
        resolve(resolve(bodySchema(request)).at("properties", "message"))

    @Test fun `the serializer module supplies static contextual and polymorphic schemas`() {
        val doc = document(envelope(SerializersModule {
            contextual(Sms.serializer())
            polymorphic(Message::class) {
                subclass(Sms::class)
                subclass(Email::class)
            }
        }))
        assertEquals(["email", "sms"], doc.message(true).at("discriminator", "mapping").keys.sorted())
        val sender = doc.resolve(doc.resolve(doc.bodySchema()).at("properties", "sender"))
        assertContains(sender.at("properties"), "text")
        assertNull(sender.at("properties")["type"])
        assertEquals(doc.message(true), doc.message(false))
    }

    @Test fun `a default reader can accept more than the registered cases`() {
        val doc = document(envelope(SerializersModule {
            contextual(Sms.serializer())
            polymorphic(Message::class) {
                subclass(Sms::class)
                defaultDeserializer { error("generation must not run a provider") }
            }
        }))
        assertContains(doc.message(true), "x-schema-warning")
        assertContains(doc.message(false).at("discriminator", "mapping"), "sms")
    }

    @Test fun `dynamic writers and contextual factories are never called during generation`() {
        val doc = document(envelope(SerializersModule {
            contextual(Sms::class) { error("no type arguments available") }
            polymorphic(Message::class) { subclass(Email::class) }
            polymorphicDefaultSerializer(Message::class) { error("no value available") }
        }))
        assertContains(doc.message(false), "x-schema-warning")
        assertContains(doc.message(true).at("discriminator", "mapping"), "email")
        assertContains(doc.resolve(doc.bodySchema()).at("properties", "sender"), "x-schema-warning")
    }
}
