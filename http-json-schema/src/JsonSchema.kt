package http.jsonschema

import http.Schema
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.cbor.Cbor
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*

/**
 * Collect the definitions of one document. [referenceTo] locates a definition by its reserved
 * name. [discriminator] may add a document-specific hint to a tagged union. The branches
 * validate their tags independently of that hint.
 */
@OptIn(ExperimentalSerializationApi::class)
class JsonSchemas(
    internal val draft: Draft = Draft.Draft202012,
    internal val referenceTo: (String) -> String = { "#/${draft.definitions}/$it" },
    internal val discriminator: JsonObjectBuilder.(String, Map<String, String>) -> Unit = { _, _ -> },
) {
    private data class Key(val layout: Layout, val encoding: Encoding, val variant: Boolean)

    private val encodings = Encodings()
    private val names = mutableMapOf<Key, String>()
    private val used = mutableSetOf<String>()
    internal val components = mutableMapOf<String, JsonObject>()

    /** A snapshot to embed at the location used by [referenceTo]. */
    fun definitions(): JsonObject = JsonObject(components.toMap())

    /** Describe the representation selected by [serializer] and [json]. */
    fun describe(serializer: KSerializer<*>, direction: Direction, json: Json = Json): JsonObject =
        describe(Schema.Described(serializer.descriptor, json.configuration.classDiscriminator, json), direction)

    internal fun describe(value: Schema.Described, direction: Direction): JsonObject {
        when (val format = value.format) {
            is Json, null -> Unit
            is Cbor -> if (format.unsupported(value.descriptor, direction)) {
                return opaque(value.descriptor, "CBOR representation outside the supported JSON subset")
            }
            else -> return opaque(value.descriptor, "the format has no derived JSON representation")
        }
        return with(encodings.forValue(value, direction)) {
            // A top-level null has no enclosing CBOR element to select the empty-map encoding.
            if (value.descriptor.isNullable && cborNulls == Direction.Encode) nullable(describe(value.descriptor.nonNullOriginal))
            else describe(value.descriptor)
        }
    }

    context(encoding: Encoding)
    internal fun describe(descriptor: SerialDescriptor): JsonObject {
        if (descriptor.isNullable) {
            val base = describe(descriptor.nonNullOriginal)
            // kotlinx.serialization CborWriter.encodeNull writes an empty map for class elements.
            // CborParser.isNull also accepts that encoding when decoding nullable values.
            val read = encoding.cborNulls == Direction.Decode
            if (read || encoding.cborNulls == Direction.Encode && descriptor.kind == StructureKind.CLASS) {
                return buildJsonObject {
                    putJsonArray("anyOf") {
                        add(base)
                        addJsonObject { put("type", "object"); put("maxProperties", 0) }
                        if (read) add(primitive("null"))
                    }
                }
            }
            return nullable(base)
        }
        // The JSON tree serializers have dedicated wire shapes. JsonElement is itself SEALED
        // and JsonNull is an empty ENUM. Neither is encoded as its descriptor kind suggests.
        when (descriptor.serialName) {
            "kotlinx.serialization.json.JsonElement" -> return buildJsonObject {}
            "kotlinx.serialization.json.JsonNull" -> return primitive("null")
            "kotlinx.serialization.json.JsonPrimitive" -> return buildJsonObject {
                putJsonArray("type") { add("null"); add("boolean"); add("number"); add("string") }
            }
        }
        fun element(index: Int) = describe(descriptor.getElementDescriptor(index))
        if (descriptor.isInline) {
            if (descriptor.serialName in unsigned) return buildJsonObject { put("type", "integer"); put("minimum", 0) }
            return element(0)
        }
        // JSON Schema 2020-12, Core 10.3 and Validation 6.1.
        return when (descriptor.kind) {
            PrimitiveKind.BOOLEAN -> primitive("boolean")
            PrimitiveKind.STRING -> primitive("string")
            PrimitiveKind.CHAR -> buildJsonObject {
                put("type", "string")
                put("minLength", 1)
                put("maxLength", 1)
                // JSON Schema counts code points. A Kotlin Char is a single UTF-16 code unit.
                put("pattern", "^[\\u0000-\\uFFFF]$")
            }
            PrimitiveKind.BYTE -> smallInteger(Byte.MIN_VALUE.toInt(), Byte.MAX_VALUE.toInt())
            PrimitiveKind.SHORT -> smallInteger(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            PrimitiveKind.INT -> primitive("integer", "int32")
            PrimitiveKind.LONG -> primitive("integer", "int64")
            PrimitiveKind.FLOAT -> primitive("number", "float")
            PrimitiveKind.DOUBLE -> primitive("number", "double")
            SerialKind.ENUM -> enumSchema(descriptor)
            StructureKind.LIST -> buildJsonObject { put("type", "array"); put("items", element(0)) }
            StructureKind.MAP -> mapSchema(descriptor)
            StructureKind.CLASS, StructureKind.OBJECT -> record(descriptor)
            PolymorphicKind.SEALED, PolymorphicKind.OPEN -> union(descriptor)
            SerialKind.CONTEXTUAL -> {
                val actual = encoding.registrations.contextual[descriptor.capturedKClass]?.descriptor
                if (actual == null || actual.kind == SerialKind.CONTEXTUAL) opaque(descriptor, "unresolved contextual serializer")
                else describe(actual)
            }
        }
    }

    internal fun reserve(base: String): String = componentName(base, used).also { used.add(it) }

    context(encoding: Encoding)
    internal fun reference(descriptor: SerialDescriptor, variant: Boolean = false, schema: (String) -> JsonObject): JsonObject {
        val key = Key(Layout(descriptor), encoding, variant)
        val name = names[key] ?: run {
            // Reserve before visiting fields so a recursive field gets the same reference.
            val fresh = reserve(descriptor.serialName.substringAfterLast('.'))
            names[key] = fresh
            components[fresh] = schema(fresh)
            fresh
        }
        return buildJsonObject { put("\$ref", referenceTo(name)) }
    }

    // Coercion treats a bad value as a missing property. It never applies to a
    // top-level enum or to the individual elements of a list.
    context(encoding: Encoding)
    internal fun property(descriptor: SerialDescriptor, optional: Boolean): JsonObject {
        val implicitNull = descriptor.isNullable && !encoding.explicitNulls
        if (implicitNull && encoding.decoding == null) return describe(descriptor.nonNullOriginal)
        if (encoding.decoding?.coerce == true && (optional || implicitNull)) {
            if (descriptor.kind == SerialKind.ENUM && descriptor.nonNullOriginal.serialName != "kotlinx.serialization.json.JsonNull")
                return nullable(primitive("string"))
            if (!descriptor.isNullable) return nullable(describe(descriptor))
        }
        return describe(descriptor)
    }

    private fun smallInteger(min: Int, max: Int) = buildJsonObject {
        put("type", "integer")
        put("format", "int32")
        put("minimum", min)
        put("maximum", max)
    }

    private fun primitive(type: String, format: String? = null) = buildJsonObject {
        put("type", type)
        format?.let { put("format", it) }
    }

    private fun nullable(schema: JsonObject): JsonObject {
        if (schema.isEmpty() || schema.size == 1 && "x-schema-warning" in schema) return schema
        val type = schema["type"]
        if (type == JsonPrimitive("null") || type is JsonArray && JsonPrimitive("null") in type) return schema
        return buildJsonObject {
            if (type != null && "enum" !in schema) {
                for ((key, value) in schema) if (key != "type") put(key, value)
                putJsonArray("type") { add(type); add("null") }
            } else putJsonArray("oneOf") { add(schema); add(primitive("null")) }
        }
    }
}

internal fun opaque(descriptor: SerialDescriptor, reason: String) = buildJsonObject {
    put("x-schema-warning", "${descriptor.serialName}: $reason")
}

private val unsigned: Set<String> = ["kotlin.UByte", "kotlin.UShort", "kotlin.UInt", "kotlin.ULong"]
private val invalidName = Regex("[^a-zA-Z0-9._-]")

/** A portable definition name, with a numeric suffix on collisions within one namespace. */
fun componentName(name: String, used: Collection<String> = []): String {
    val base = name.replace(invalidName, "_").ifEmpty { "_" }
    if (base !in used) return base
    var i = 2
    while ("$base$i" in used) i++
    return "$base$i"
}
