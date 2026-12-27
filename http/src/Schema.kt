package http

import kotlinx.serialization.SerialFormat
import kotlinx.serialization.descriptors.SerialDescriptor

/** The value as it travels over HTTP, before a transform maps it to a domain type. */
sealed interface Schema {
    enum class Type { String, Integer, Number, Boolean }

    data class Primitive(val type: Type, val format: String? = null, val unsigned: Boolean = false) : Schema
    data class Enumeration(val values: List<String>) : Schema
    data class Array(val items: Schema, val unique: Boolean = false) : Schema
    /** A descriptor needs its format's naming rules and serializer registrations to describe the wire. */
    data class Described(
        val descriptor: SerialDescriptor,
        val discriminator: String = "type",
        val format: SerialFormat? = null,
    ) : Schema
    data object Binary : Schema
    data object Any : Schema
}
