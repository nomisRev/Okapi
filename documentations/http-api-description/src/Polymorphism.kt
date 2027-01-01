@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.jsonschema

import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*

// SEALED is also the kind of arbitrary content serializers. Only the generated serializer's
// type/value layout exposes an index of all the alternatives, keyed by serialized name.
private fun SerialDescriptor.sealedCases(): List<SerialDescriptor> {
    if (elementsCount != 2 || getElementName(0) != "type" || getElementName(1) != "value") return []
    val cases = getElementDescriptor(1)
    if (cases.kind != SerialKind.CONTEXTUAL) return []
    return List(cases.elementsCount) { index ->
        val case = cases.getElementDescriptor(index)
        if (cases.getElementName(index) != case.serialName) return []
        case
    }
}

context(encoding: Encoding)
internal fun JsonSchemas.union(descriptor: SerialDescriptor): JsonObject {
    val base = encoding.registrations.base(descriptor)
    if (base in encoding.dynamic) return opaque(descriptor, "dynamic polymorphic provider")
    val registered = encoding.registrations.subtypes[base].orEmpty().map { it.descriptor }.sortedBy { it.serialName }
    val cases = if (descriptor.kind == PolymorphicKind.OPEN) registered else {
        // An abstract branch is a placeholder for subclasses registered under the sealed base.
        val declared = descriptor.sealedCases()
        if (declared.isEmpty()) return opaque(descriptor, "no known alternatives")
        (declared.filterNot { it.kind == PolymorphicKind.OPEN } + registered).distinctBy { it.serialName }
    }
    if (cases.isEmpty()) return opaque(descriptor, "no known alternatives")
    val field = encoding.tag(descriptor)
    if (!encoding.array && encoding.mode != ClassDiscriminatorMode.NONE) {
        for (case in cases) {
            if (case.isInline || case.kind != StructureKind.CLASS && case.kind != StructureKind.OBJECT)
                return opaque(descriptor, "${case.serialName} has no object layout for a discriminator")
            if ((0 until case.elementsCount).any { encoding.field(case, it) == field })
                return opaque(descriptor, "${case.serialName} already declares the discriminator $field")
        }
    }
    return reference(descriptor) { name ->
        // JSON Schema 2020-12, Core 10.2.1. Without a tag, two records can match the same value.
        when {
            encoding.array -> tuples(cases)
            encoding.mode == ClassDiscriminatorMode.NONE -> buildJsonObject {
                putJsonArray("anyOf") { for (case in cases) add(describe(case)) }
                put("x-schema-warning", "The encoder omits the discriminator required by the polymorphic decoder.")
            }
            else -> tagged(name, cases, field)
        }
    }
}

// JSON Schema 2020-12, Core 10.3.1.1. A fixed pair of a tag and its payload.
context(encoding: Encoding)
private fun JsonSchemas.tuples(cases: List<SerialDescriptor>) = buildJsonObject {
    putJsonArray("oneOf") {
        for (case in cases) addJsonObject {
            put("type", "array")
            put("minItems", 2)
            put("maxItems", 2)
            putJsonArray(draft.prefix) {
                addJsonObject { put("const", case.serialName) }
                add(describe(case))
            }
        }
    }
}

// JSON Schema 2020-12, Core 11.3. Close the composed object after both parts have contributed
// their properties. A closed record inside allOf would reject its own discriminator.
// Draft 7 Validation 6.5.6 sees only sibling properties, so put the tag on the record itself.
context(encoding: Encoding)
private fun JsonSchemas.tagged(name: String, cases: List<SerialDescriptor>, field: String) = buildJsonObject {
    val mapping = mutableMapOf<String, String>()
    put("type", "object")
    putJsonArray("required") { add(field) }
    putJsonArray("oneOf") {
        for (case in cases) {
            val tag = case.serialName
            val variant = reserve(name + "_" + componentName(tag.substringAfterLast('.')))
            val ref = referenceTo(variant)
            mapping[tag] = ref
            components[variant] = if (draft == Draft.Draft07) {
                fields(case, field, encoding.closed(case))
            } else buildJsonObject {
                putJsonArray("allOf") {
                    add(record(case, variant = true))
                    addJsonObject {
                        putJsonArray("required") { add(field) }
                        putJsonObject("properties") {
                            putJsonObject(field) { put("const", tag) }
                        }
                    }
                }
                if (encoding.closed(case)) put("unevaluatedProperties", false)
            }
            addJsonObject { put("\$ref", ref) }
        }
    }
    discriminator.invoke(this, field, mapping)
}
