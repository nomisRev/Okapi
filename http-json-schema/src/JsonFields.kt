@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package http.jsonschema

import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*

// JSON Schema 2020-12, Core 10.2.1 and Validation 6.5.3. Each required property
// needs at least one spelling. The decoder accepts both spellings in the same object.
context(encoding: Encoding)
internal fun JsonSchemas.record(descriptor: SerialDescriptor, variant: Boolean = false): JsonObject = reference(descriptor, variant) {
    val tag = if (!variant && encoding.mode == ClassDiscriminatorMode.ALL_JSON_OBJECTS) encoding.tag(descriptor) else null
    fields(descriptor, tag, closed = !variant && encoding.closed(descriptor))
}

context(encoding: Encoding)
internal fun JsonSchemas.fields(descriptor: SerialDescriptor, tag: String?, closed: Boolean): JsonObject {
    val fields = List(descriptor.elementsCount) { index -> encoding.field(descriptor, index) }
    require(fields.distinct().size == fields.size && tag !in fields) { "Duplicate JSON property in ${descriptor.serialName}" }
    val required = fields.indices.filter { index ->
        val implicitNull = !encoding.explicitNulls && descriptor.getElementDescriptor(index).isNullable
        !descriptor.isElementOptional(index) && !implicitNull
    }
    val aliases = fields.mapIndexed { index, _ ->
        encoding.aliases(descriptor, index).filterNot { it in fields }
    }
    val [single, alternatives] = required.partition { aliases[it].isEmpty() }
    return buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            if (tag != null) putJsonObject(tag) { put("const", descriptor.serialName) }
            for ([index, field] in fields.withIndex()) {
                val schema = property(descriptor.getElementDescriptor(index), descriptor.isElementOptional(index))
                put(field, schema)
                for (alias in aliases[index]) put(alias, schema)
            }
        }
        if (tag != null || single.isNotEmpty()) putJsonArray("required") {
            if (tag != null) add(tag)
            for (index in single) add(fields[index])
        }
        if (alternatives.isNotEmpty()) putJsonArray("allOf") {
            for (index in alternatives) addJsonObject {
                putJsonArray("anyOf") {
                    for (name in aliases[index] + fields[index]) addJsonObject {
                        putJsonArray("required") { add(name) }
                    }
                }
            }
        }
        if (closed) put("additionalProperties", false)
    }
}

// JSON Schema 2020-12, Validation 6.1.2 and 6.3.3. JSON Schema patterns have
// no portable case-insensitive flag. Escape punctuation as Unicode literals.
context(encoding: Encoding)
internal fun enumSchema(descriptor: SerialDescriptor): JsonObject = buildJsonObject {
    val names: Set<String> = buildSet {
        for (index in 0 until descriptor.elementsCount) {
            add(descriptor.getElementName(index))
            addAll(encoding.aliases(descriptor, index))
        }
    }
    put("type", "string")
    when {
        encoding.decoding?.ignoreCase != true -> putJsonArray("enum") { for (name in names) add(name) }
        names.any { name -> name.any { it.code > 127 } } ->
            put("x-schema-warning", "Unicode case-insensitive enum lookup is performed by the decoder.")
        else -> put("pattern", names.joinToString("|", "^(?:", ")$") { name ->
            buildString {
                for (char in name) when {
                    char.isLetter() -> append('[').append(char.lowercaseChar()).append(char.uppercaseChar()).append(']')
                    char.isDigit() -> append(char)
                    else -> append("\\u").append(char.code.toString(16).padStart(4, '0'))
                }
            }
        })
    }
}

context(encoding: Encoding)
private fun SerialDescriptor.keyKind(): SerialKind = when {
    isInline -> getElementDescriptor(0).keyKind()
    kind == SerialKind.CONTEXTUAL -> encoding.registrations.contextual[capturedKClass]?.descriptor
        ?.takeUnless { it.kind == SerialKind.CONTEXTUAL }?.keyKind() ?: kind
    else -> kind
}

// JSON Schema 2020-12, Core 10.3.1.1–2 and 10.3.2.4. A prefix can fix the first pair only.
// Every subsequent item can still be checked against the key and value types.
context(encoding: Encoding)
internal fun JsonSchemas.mapSchema(descriptor: SerialDescriptor): JsonObject {
    val key = descriptor.getElementDescriptor(0)
    val kind = key.keyKind()
    if (kind == SerialKind.CONTEXTUAL) return opaque(descriptor, "unresolved contextual map key")
    val value = descriptor.getElementDescriptor(1)
    if (kind is PrimitiveKind || kind == SerialKind.ENUM) return buildJsonObject {
        put("type", "object")
        if (kind == SerialKind.ENUM && !key.isNullable) put("propertyNames", describe(key))
        put("additionalProperties", describe(value))
    }
    if (!encoding.structuredKeys) return opaque(descriptor, "structured keys require allowStructuredMapKeys")
    val pair = JsonArray([describe(key), describe(value)])
    return buildJsonObject {
        put("type", "array")
        put(draft.prefix, pair)
        putJsonObject(draft.rest) { put("anyOf", pair) }
        putJsonObject("not") { put("minItems", 1); put("maxItems", 1) }
        put("x-schema-warning", "Keys and values alternate. Only the first pair has fixed positions in this schema.")
    }
}
