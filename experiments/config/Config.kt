package config

import arrow.core.NonEmptyList
import arrow.core.nonEmptyListOf
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import arrow.core.raise.context.zipOrAccumulate
import arrow.core.raise.recover

data object Unavailable

class Source(val name: String, internal val lookup: context(Raise<Unavailable>) (String) -> String?)

sealed interface Problem {
    data class Missing(val key: String, val searched: List<String>) : Problem
    data class Invalid(val key: String, val source: String, val expected: String) : Problem
    data class Unreadable(val key: String, val source: String) : Problem
}

typealias Problems = NonEmptyList<Problem>

enum class Presence { Required, Optional, Defaulted }
data class Field(val key: String, val expected: String, val presence: Presence)
data class Origin(val key: String, val source: String?, val presence: Presence)
class Loaded<A>(val value: A, val origins: List<Origin>)

class Config<A> internal constructor(
    val fields: List<Field>,
    internal val read: context(Raise<Problems>) (List<Source>) -> Loaded<A>,
) {
    context(_: Raise<Problems>)
    fun load(first: Source, vararg fallback: Source): Loaded<A> = read(listOf(first, *fallback))

    fun <B> map(transform: (A) -> B): Config<B> = Config(fields) { sources ->
        val loaded = read(sources)
        Loaded(transform(loaded.value), loaded.origins)
    }
}

class Decoder<A : Any>(val expected: String, val parse: (String) -> A?) {
    operator fun invoke(key: String) = Setting(key, this)
}

class Setting<A : Any>(private val key: String, private val decoder: Decoder<A>) {
    fun required(): Config<A> = describe(Presence.Required) { value, sources ->
        value ?: raise(nonEmptyListOf(Problem.Missing(key, sources.map { it.name })))
    }

    fun optional(): Config<A?> = describe(Presence.Optional) { value, _ -> value }
    fun default(value: A): Config<A> = describe(Presence.Defaulted) { found, _ -> found ?: value }

    private fun <B> describe(
        presence: Presence,
        resolve: context(Raise<Problems>) (A?, List<Source>) -> B,
    ): Config<B> = Config(listOf(Field(key, decoder.expected, presence))) { sources ->
        val found = sources.firstNotNullOfOrNull { source ->
            val raw = recover({ source.lookup(key) }) { _: Unavailable ->
                raise(nonEmptyListOf(Problem.Unreadable(key, source.name)))
            }
            raw?.let { source.name to it }
        }
        val value = found?.let { (source, raw) ->
            decoder.parse(raw) ?: raise(nonEmptyListOf(Problem.Invalid(key, source, decoder.expected)))
        }
        Loaded(resolve(value, sources), listOf(Origin(key, found?.first, presence)))
    }
}

fun <A, B, C> config(left: Config<A>, right: Config<B>, build: (A, B) -> C): Config<C> =
    Config(left.fields + right.fields) { sources ->
        zipOrAccumulate(
            combine = { a: Problems, b -> a + b },
            action1 = { left.read(sources) },
            action2 = { right.read(sources) },
        ) { a, b -> Loaded(build(a.value, b.value), a.origins + b.origins) }
    }

class Secret(private val text: String) {
    fun reveal(): String = text
    override fun toString(): String = "[redacted]"
}

val secret = Decoder("non-empty secret") { it.takeIf(String::isNotEmpty)?.let(::Secret) }
