package io.github.nomisrev.config

import arrow.core.nonEmptyListOf
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.recover

enum class Presence { Required, Optional, Defaulted }

/** Safe to inspect before startup. A default itself may contain a secret. */
data class Field(val key: String, val expected: String, val presence: Presence, val description: String?)

class Loaded<A> internal constructor(val value: A, val origins: List<Origin>) {
    data class Origin(val key: String, val source: String?, val presence: Presence)

    fun explain(): String = origins.joinToString("\n") {
        "${it.key}  ${it.source ?: if (it.presence == Presence.Defaulted) "default" else "absent"}"
    }
}

class Config<A> internal constructor(
    val fields: List<Field>,
    internal val read: context(Raise<Problems>) (Source, String) -> Loaded<A>,
) {
    /** Each setting looks up its own key, in order, and stops at the first definition. */
    context(_: Raise<Problems>)
    fun load(source: Source): Loaded<A> = read(source, "")

    fun loadOrThrow(source: Source): A =
        recover({ load(source).value }) { problems: Problems -> throw ConfigException(problems) }

    fun <B> map(transform: (A) -> B): Config<B> = Config(fields) { source, prefix ->
        val loaded = read(source, prefix)
        Loaded(transform(loaded.value), loaded.origins)
    }

    /** Reuse one description under e.g. PRIMARY_HOST and REPLICA_HOST. */
    fun prefixed(prefix: String): Config<A> =
        Config(fields.map { it.copy(key = "${prefix}_${it.key}") }) { source, outer ->
            read(source, "$outer${prefix}_")
        }

    fun help(): String = fields.joinToString("\n") {
        listOfNotNull(it.key, it.expected, it.presence.name, it.description).joinToString("  ")
    }

    /** Empty assignments override defaults, so leave optional and defaulted keys commented out. */
    fun envTemplate(): String = fields.joinToString("\n") {
        if (it.presence == Presence.Required) "${it.key}=" else "# ${it.key}="
    }
}

class Setting<A : Any> internal constructor(
    private val key: String,
    private val decoder: Decoder<A>,
    private val description: String? = null,
    private val rules: List<Pair<String, (A) -> Boolean>> = emptyList(),
) {
    fun described(text: String): Setting<A> = Setting(key, decoder, text, rules)

    fun validate(expected: String, test: (A) -> Boolean): Setting<A> =
        Setting(key, decoder, description, rules + (expected to test))

    fun required(): Config<A> = describe(Presence.Required) { found, name, source ->
        found ?: raise(nonEmptyListOf(Problem.Missing(name, source.layers.map { it.name })))
    }

    fun optional(): Config<A?> = describe(Presence.Optional) { found, _, _ -> found }

    fun default(value: A): Config<A> {
        require(rules.all { it.second(value) }) { "Invalid default for $key" }
        return describe(Presence.Defaulted) { found, _, _ -> found ?: value }
    }

    private fun <B> describe(
        presence: Presence,
        resolve: context(Raise<Problems>) (A?, String, Source) -> B,
    ): Config<B> {
        val expected = (listOf(decoder.expected) + rules.map { it.first }).joinToString(", ")
        return Config(listOf(Field(key, expected, presence, description))) { source, prefix ->
            val name = prefix + key
            val found = source.find(name)
            val value = found?.let { [label, input] ->
                val decoded = decoder.decode(input)
                    ?: raise(nonEmptyListOf(Problem.Invalid(name, label, decoder.expected)))
                for ([reason, test] in rules) {
                    if (!test(decoded)) raise(nonEmptyListOf(Problem.Invalid(name, label, reason)))
                }
                decoded
            }
            Loaded(resolve(value, name, source), listOf(Loaded.Origin(name, found?.first, presence)))
        }
    }
}
