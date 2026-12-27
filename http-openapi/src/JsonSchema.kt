package http.openapi

import http.Schema
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*

// OpenAPI 3.2, 4.7 and 4.24. Names are local to one document. Reserve the name before
// walking the properties so that a recursive property can already refer to its enclosing type.
@OptIn(ExperimentalSerializationApi::class)
internal class JsonSchemas {
    private data class Key(val descriptor: SerialDescriptor, val encoding: Encoding, val variant: Boolean)

    private val encodings = Encodings()
    private val names = mutableMapOf<Key, String>()
    private val used = mutableSetOf<String>()
    val components = mutableMapOf<String, JsonObject>()

    fun describe(value: Schema.Described, request: Boolean): JsonObject =
        with(encodings.forBody(value, request)) { describe(value.descriptor) }

    context(encoding: Encoding)
    internal fun describe(descriptor: SerialDescriptor): JsonObject {
        if (descriptor.isNullable) return nullable(describe(descriptor.nonNullOriginal))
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
            PrimitiveKind.CHAR, PrimitiveKind.STRING -> primitive("string")
            PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT -> primitive("integer", "int32")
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

    internal fun reserve(base: String): String = uniqueName(base, used).also { used.add(it) }

    context(encoding: Encoding)
    internal fun reference(descriptor: SerialDescriptor, variant: Boolean = false, schema: (String) -> JsonObject): JsonObject {
        val key = Key(descriptor, encoding, variant)
        val name = names[key] ?: run {
            val fresh = reserve(componentName(descriptor.serialName.substringAfterLast('.')))
            names[key] = fresh
            components[fresh] = schema(fresh)
            fresh
        }
        return buildJsonObject { put("\$ref", "#/components/schemas/$name") }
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
internal fun componentName(name: String): String = name.replace(invalidName, "_").ifEmpty { "_" }

internal fun uniqueName(base: String, used: Collection<String>): String {
    if (base !in used) return base
    var i = 2
    while ("$base$i" in used) i++
    return "$base$i"
}
