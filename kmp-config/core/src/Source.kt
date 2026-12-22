package io.github.nomisrev.config

import arrow.core.nonEmptyListOf
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.recover

/** In a browser supply a map of public settings instead. */
expect fun environment(): Source

internal class Layer(val name: String, val lookup: context(Raise<Unavailable>) (String) -> Input?)

class Source internal constructor(internal val layers: List<Layer>) {
    constructor(name: String, lookup: context(Raise<Unavailable>) (String) -> String?) :
        this(listOf(Layer(name) { key -> lookup(key)?.let(Input::Text) }))

    /** Earlier sources win per key. A parse error or denied read stops the search. */
    infix fun overrides(other: Source): Source = Source(layers + other.layers)

    context(_: Raise<Problems>)
    internal fun find(key: String): Pair<String, Input>? {
        for (layer in layers) {
            val value = recover({ layer.lookup(key) }) { _: Unavailable ->
                raise(nonEmptyListOf(Problem.Unreadable(key, layer.name)))
            }
            if (value != null) return layer.name to value
        }
        return null
    }
}

fun source(name: String, values: Map<String, String>): Source {
    val snapshot = values.toMap()
    return Source(name) { snapshot[it] }
}

/** Input for document adapters. Keep array items separate, including strings containing commas. */
sealed interface Input {
    class Text(val value: String) : Input
    class Items(val values: List<Input>) : Input
    class Record(val entries: Map<String, Input>) : Input
    data object Null : Input
}

/** A nested record uses the same underscore separator as Config.prefixed. Reject ambiguous paths. */
context(_: Raise<Problems>)
fun document(name: String, root: Input): Source {
    if (root !is Input.Record) raise(nonEmptyListOf(Problem.Malformed(name)))
    val values = mutableMapOf<String, Input>()
    fun visit(record: Input.Record, prefix: String) {
        for ((key, input) in record.entries) {
            val path = prefix + key
            if (values.put(path, input) != null) raise(nonEmptyListOf(Problem.Malformed(name)))
            if (input is Input.Record) visit(input, "${path}_")
        }
    }
    visit(root, "")
    return Source(listOf(Layer(name) { values[it] }))
}
