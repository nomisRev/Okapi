package io.github.nomisrev.config

import kotlin.time.Duration

/** Return null on bad input. [expected] must be safe to print in diagnostics. */
class Decoder<A : Any> internal constructor(
    val expected: String,
    internal val parse: (String) -> A?,
    private val items: ((List<Input>) -> A?)?,
) {
    constructor(expected: String, parse: (String) -> A?) : this(expected, parse, null)

    operator fun invoke(key: String): Setting<A> = Setting(key, this)

    internal fun decode(input: Input): A? = when (input) {
        is Input.Text -> parse(input.value)
        is Input.Items -> items?.invoke(input.values)
        is Input.Record, Input.Null -> null
    }
}

val string = Decoder("string") { it }
val int = Decoder("integer", String::toIntOrNull)
val long = Decoder("long", String::toLongOrNull)
val double = Decoder("double", String::toDoubleOrNull)
val boolean = Decoder("true or false", String::toBooleanStrictOrNull)
val duration = Decoder("duration", Duration::parseOrNull)
val secret = Decoder("non-empty secret") { it.takeIf(String::isNotEmpty)?.let(::Secret) }

inline fun <reified A : Enum<A>> enum(key: String): Setting<A> {
    val values = enumValues<A>()
    return Decoder(values.joinToString(" or ") { it.name }) { text ->
        values.firstOrNull { it.name == text }
    }(key)
}

/** Flat sources use comma-separated values. Document arrays preserve item boundaries. */
fun <A : Any> list(item: Decoder<A>, key: String): Setting<List<A>> {
    fun decode(values: List<Input>): List<A>? = values.map { item.decode(it) ?: return null }
    return Decoder("list of ${item.expected}", { text ->
        decode(text.split(',').map { Input.Text(it.trim()) })
    }, ::decode)(key)
}

/** Masks accidental stringification. The original string remains in memory. */
class Secret(private val text: String) {
    fun reveal(): String = text
    override fun toString(): String = "[redacted]"
}
