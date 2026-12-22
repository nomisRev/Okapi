package http

import kotlinx.serialization.descriptors.SerialDescriptor

/** The value as it travels over HTTP, before a transform maps it to a domain type. */
sealed interface Schema {
    enum class Type { String, Integer, Number, Boolean }

    data class Primitive(val type: Type, val format: String? = null, val unsigned: Boolean = false) : Schema
    data class Enumeration(val values: List<String>) : Schema
    data class Array(val items: Schema, val unique: Boolean = false) : Schema
    data class Described(val descriptor: SerialDescriptor, val discriminator: String = "type") : Schema
    data object Binary : Schema
    data object Any : Schema
}
