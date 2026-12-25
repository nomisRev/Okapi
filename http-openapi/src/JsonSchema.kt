package http.openapi

import http.Schema
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*

// OpenAPI 3.2, 4.7 and 4.24. Names are local to one document. Reserve the name before
// walking the properties so that a recursive property can already refer to its enclosing type.
@OptIn(ExperimentalSerializationApi::class)
internal class JsonSchemas {
    private val names = mutableMapOf<Schema.Described, String>()
    private val used = mutableSetOf<String>()
    val components = mutableMapOf<String, JsonObject>()

    fun describe(value: Schema.Described): JsonObject = describe(value.descriptor, value.discriminator)

    private fun describe(descriptor: SerialDescriptor, discriminator: String): JsonObject {
        if (descriptor.isNullable) return nullable(describe(descriptor.nonNullOriginal, discriminator))
        fun element(index: Int) = describe(descriptor.getElementDescriptor(index), discriminator)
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
            SerialKind.ENUM -> buildJsonObject {
                put("type", "string")
                putJsonArray("enum") { for (index in 0 until descriptor.elementsCount) add(descriptor.getElementName(index)) }
            }
            StructureKind.LIST -> buildJsonObject { put("type", "array"); put("items", element(0)) }
            StructureKind.MAP -> buildJsonObject { put("type", "object"); put("additionalProperties", element(1)) }
            StructureKind.CLASS, StructureKind.OBJECT, PolymorphicKind.SEALED -> reference(descriptor, discriminator)
            SerialKind.CONTEXTUAL, PolymorphicKind.OPEN -> buildJsonObject {}
        }
    }

    private fun reference(descriptor: SerialDescriptor, discriminator: String): JsonObject {
        val key = Schema.Described(descriptor, discriminator)
        val name = names[key] ?: run {
            val base = componentName(descriptor.serialName.substringAfterLast('.'))
            val fresh = uniqueName(base, used)
            used += fresh
            names[key] = fresh
            components[fresh] = if (descriptor.kind == PolymorphicKind.SEALED) {
                sealedType(fresh, descriptor.getElementDescriptor(1), discriminator)
            } else record(descriptor, discriminator)
            fresh
        }
        return buildJsonObject { put("\$ref", "#/components/schemas/$name") }
    }

    private fun record(descriptor: SerialDescriptor, discriminator: String) = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            for (index in 0 until descriptor.elementsCount) {
                put(descriptor.getElementName(index), describe(descriptor.getElementDescriptor(index), discriminator))
            }
        }
        val required = buildList {
            for (index in 0 until descriptor.elementsCount) if (!descriptor.isElementOptional(index)) add(descriptor.getElementName(index))
        }
        if (required.isNotEmpty()) put("required", JsonArray(required.map { JsonPrimitive(it) }))
    }

    // OpenAPI 3.2, 4.25. Map each serialized tag to a named variant. A subclass serialized
    // directly has no discriminator, so the const belongs only to its use in this union.
    private fun sealedType(name: String, variants: SerialDescriptor, discriminator: String) = buildJsonObject {
        val mapping = mutableMapOf<String, String>()
        put("type", "object")
        putJsonArray("required") { add(discriminator) }
        putJsonArray("oneOf") {
            for (index in 0 until variants.elementsCount) {
                val tag = variants.getElementName(index)
                val variant = uniqueName(name + "_" + componentName(tag.substringAfterLast('.')), used)
                used += variant
                val ref = "#/components/schemas/$variant"
                mapping[tag] = ref
                components[variant] = buildJsonObject {
                    putJsonArray("allOf") {
                        add(describe(variants.getElementDescriptor(index), discriminator))
                        addJsonObject {
                            putJsonObject("properties") {
                                putJsonObject(discriminator) { put("const", tag) }
                            }
                        }
                    }
                }
                addJsonObject { put("\$ref", ref) }
            }
        }
        putJsonObject("discriminator") {
            put("propertyName", discriminator)
            putJsonObject("mapping") { for ([tag, ref] in mapping) put(tag, ref) }
        }
    }

    private fun primitive(type: String, format: String? = null) = buildJsonObject {
        put("type", type)
        format?.let { put("format", it) }
    }

    private fun nullable(schema: JsonObject): JsonObject {
        if (schema.isEmpty()) return schema
        val type = schema["type"]
        return buildJsonObject {
            if (type != null && "enum" !in schema) {
                for ((key, value) in schema) if (key != "type") put(key, value)
                putJsonArray("type") { add(type); add("null") }
            } else putJsonArray("oneOf") { add(schema); add(primitive("null")) }
        }
    }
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
