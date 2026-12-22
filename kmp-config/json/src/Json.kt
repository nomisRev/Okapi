package io.github.nomisrev.config

import arrow.core.nonEmptyListOf
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

context(_: Raise<Problems>)
fun json(text: String, name: String = "json"): Source {
    val root = try {
        Json.parseToJsonElement(text)
    } catch (_: SerializationException) {
        raise(nonEmptyListOf(Problem.Malformed(name)))
    }
    return json(root, name)
}

/** Use an already parsed document, including a record inside a provider response. */
context(_: Raise<Problems>)
fun json(root: JsonElement, name: String = "json"): Source = document(name, root.input())

// RFC 8259, 4 and 5. Preserve object keys and array boundaries before decoding.
private fun JsonElement.input(): Input = when (this) {
    JsonNull -> Input.Null
    is JsonPrimitive -> Input.Text(content)
    is JsonArray -> Input.Items(map { it.input() })
    is JsonObject -> Input.Record(mapValues { it.value.input() })
}
