@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.openapi

import http.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.cbor.*
import kotlinx.serialization.json.*
import kotlinx.serialization.protobuf.*
import kotlin.test.*

class BinarySchemaTest {
    @Serializable private data class Record(@ProtoNumber(7) val id: Int)
    @Serializable @CborArray private data class Tuple(val id: Int)
    @Serializable private data class Labelled(@CborLabel(42) val id: Int)

    @Test fun `negotiation preserves the Protobuf schema separately from JSON`() {
        val formats = json or Format(MediaType("application/protobuf"), ProtoBuf)
        val content = operationOf(Endpoint(Method.GET, "book", ok(formats<Record>())))
            .at("responses", "200", "content")
        assertContains(content.at("application/json", "schema"), "\$ref")
        val wire = content.at("application/protobuf")
        assertContains(wire.getValue("x-protobuf-schema").jsonPrimitive.content, "int32 id = 7")
        assertFalse("\$ref" in wire.at("schema"))
    }

    @Test fun `CBOR tuples and numeric labels do not reuse an object with string keys`() {
        val cbor = Format(MediaType.Application.Cbor, Cbor.CoseCompliant)
        for (body in [cbor<Tuple>(), cbor<Labelled>(), cbor<Map<Int, String>>()]) {
            val schema = operationOf(Endpoint(Method.GET, "data", ok(body)))
                .at("responses", "200", "content", "application/cbor", "schema")
            assertContains(schema, "x-schema-warning")
            assertFalse("\$ref" in schema)
        }
    }

    @Test fun `byte bounds count octets instead of string length`() {
        val wire = operationOf(Endpoint(Method.GET, "data", ok(bytes().byteSize(max = 40L))))
            .at("responses", "200", "content", "application/octet-stream")
        assertEquals(JsonPrimitive(40), wire["x-maxBytes"])
        assertFalse("maxLength" in wire.at("schema"))
    }
}
