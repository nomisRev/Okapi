@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.jsonschema

import http.ByteSize
import http.Doc
import http.MediaType
import http.Schema
import kotlinx.serialization.*
import kotlinx.serialization.cbor.*
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.schema.ProtoBufSchemaGenerator

/** The representation shared by the OpenAPI media type and AsyncAPI message. */
class BodySchema internal constructor(
    val schema: JsonObject?,
    val protobuf: String?,
    val warning: String?,
    private val size: ByteSize?,
) {
    /** Byte counts are independent of character count and of the number of items in a collection. */
    fun byteBounds(builder: JsonObjectBuilder) {
        size?.let {
            if (it.min > 0) builder.put("x-minBytes", it.min)
            it.max?.let { max -> builder.put("x-maxBytes", max) }
        }
    }
}

fun JsonSchemas.bodySchema(doc: Doc, direction: Direction, media: MediaType = doc.mediaTypes.single()): BodySchema {
    val wire = doc.mediaSchemas[media] ?: doc.schema
    val size = doc.constraints.filterIsInstance<ByteSize>().singleOrNull()
    if (wire is Schema.Described && wire.format is ProtoBuf) {
        val root = wire.descriptor
        // kotlinx.serialization emits proto2, including @ProtoNumber and @ProtoType.
        val source = if (root.isInline || root.kind != StructureKind.CLASS && root.kind != StructureKind.OBJECT) null
        else try {
            ProtoBufSchemaGenerator.generateSchemaText(root)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
        val warning = if (source == null) "No native Protobuf schema for ${root.serialName}" else null
        return BodySchema(null, source, warning, size)
    }
    val logical = describe(doc, direction, media)
    val warning = (logical["x-schema-warning"] as? JsonPrimitive)?.content
    return BodySchema(logical, null, warning, size)
}

// RFC 8949, 3 and 6.1. JSON Schema describes the JSON-compatible subset of decoded CBOR.
// Stop at the first incompatible nested type, before issuing any component references.
internal fun Cbor.unsupported(root: SerialDescriptor, direction: Direction): Boolean =
    Registrations().contains(root) { d ->
        val config = configuration
        val read = direction == Direction.Decode
        d.kind is PolymorphicKind || d.kind == SerialKind.CONTEXTUAL || d.kind == PrimitiveKind.CHAR ||
            d.kind == StructureKind.MAP && d.getElementDescriptor(0).let { it.kind != PrimitiveKind.STRING || it.isNullable } ||
            d.nonNullOriginal.serialName == "kotlin.ByteArray" && config.alwaysUseByteString ||
            d.annotations.any { it is CborArray || it is ObjectTags || it is JsonIgnoreUnknownKeys } ||
            (0 until d.elementsCount).any { index ->
                d.getElementAnnotations(index).any {
                    it is ByteString || it is KeyTags || it is ValueTags ||
                        it is CborLabel && (read || config.preferCborLabelsOverNames)
                }
            }
    }
