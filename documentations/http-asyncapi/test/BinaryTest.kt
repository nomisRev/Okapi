@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.asyncapi

import http.*
import http.docs.ApiInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.cbor.*
import kotlinx.serialization.json.*
import kotlinx.serialization.protobuf.*
import kotlin.test.*

class BinaryTest {
    @Serializable private data class Book(@SerialName("book_id") @ProtoNumber(7) val id: Int, val title: String)
    @Serializable private data class Packet(@ByteString val bytes: ByteArray)
    @Serializable private data class OptionalBook(val book: Book?)
    @Serializable private data class OptionalPacket(val bytes: ByteArray?)

    private val info = ApiInfo("Library", "1")
    private val cbor = Format(MediaType.Application.Cbor, Cbor)
    private val proto = Format(MediaType("application/protobuf"), ProtoBuf)

    private fun <A : Any> message(body: Body<A>): JsonObject {
        val doc = asyncApi(info, [WebSocketEndpoint("books").messages(body, body)])
        val channel = doc.getValue("channels").jsonObject.values.single().jsonObject
        return channel.getValue("messages").jsonObject.values.single().jsonObject
    }

    @Test fun `CBOR records retain their field names and types`() {
        val book = message(cbor<Book>())
        assertEquals(JsonPrimitive("application/cbor"), book["contentType"])
        assertEquals(JsonPrimitive("#/components/schemas/Book"), book.getValue("payload").jsonObject["\$ref"])
    }

    @Test fun `a CBOR byte string cannot be advertised as an array of numbers`() {
        val packet = message(cbor<Packet>())
        assertFalse("payload" in packet)
        assertTrue("x-schema-warning" in packet)
    }

    @Test fun `the configured CBOR byte encoding also applies to nullable fields`() {
        val format = Format(MediaType.Application.Cbor, Cbor { alwaysUseByteString = true })
        assertTrue("x-schema-warning" in message(format<OptionalPacket>()))
    }

    @Test fun `a Protobuf primitive has no root message declaration`() {
        val result = message(proto<Int>())
        assertFalse("payload" in result)
        assertTrue("x-schema-warning" in result)
    }

    @Test fun `CBOR uses an empty map for a null nested record`() {
        val socket = WebSocketEndpoint("optional").messages(text(), cbor<OptionalBook>())
        val doc = asyncApi(info, [socket])
        val schema = doc.getValue("components").jsonObject.getValue("schemas").jsonObject
            .getValue("OptionalBook").jsonObject.getValue("properties").jsonObject.getValue("book").jsonObject
        assertTrue(schema.getValue("anyOf").jsonArray.any { it.jsonObject["maxProperties"] == JsonPrimitive(0) })
    }

    @Test fun `Protobuf carries the native proto2 schema and explicit field number`() {
        val book = message(proto<Book>())
        val payload = book.getValue("payload").jsonObject
        assertEquals(JsonPrimitive("application/vnd.google.protobuf;version=2"), payload["schemaFormat"])
        assertContains(payload.getValue("schema").jsonPrimitive.content, "int32 book_id = 7")
    }

    @Test fun `raw binary advertises byte counts without claiming base64 or text`() {
        val file = message(bytes().byteSize(min = 2L, max = 48L))
        assertEquals(JsonPrimitive(2), file["x-minBytes"])
        assertEquals(JsonPrimitive(48), file["x-maxBytes"])
        assertFalse("payload" in file)
    }
}
