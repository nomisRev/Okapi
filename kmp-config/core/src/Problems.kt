package io.github.nomisrev.config

import arrow.core.NonEmptyList

typealias Problems = NonEmptyList<Problem>

/** Only keys, source labels and expectations. A parser's exception may include the input. */
sealed interface Problem {
    data class Missing(val key: String, val searched: List<String>) : Problem
    data class Invalid(val key: String, val source: String, val expected: String) : Problem
    data class Unreadable(val key: String, val source: String) : Problem
    data class UnavailableSource(val source: String) : Problem
    data class Malformed(val source: String, val line: Int? = null) : Problem
}

fun Problems.report(): String = joinToString("\n") {
    when (it) {
        is Problem.Missing -> "${it.key} missing in ${it.searched.joinToString()}"
        is Problem.Invalid -> "${it.key} in ${it.source} expected ${it.expected}"
        is Problem.Unreadable -> "${it.key} unreadable in ${it.source}"
        is Problem.UnavailableSource -> "Cannot read ${it.source}"
        is Problem.Malformed -> "Malformed configuration in ${it.source}" + (it.line?.let { n -> " at line $n" } ?: "")
    }
}

class ConfigException(val problems: Problems) : IllegalArgumentException(problems.report())

/** Raise this from a lookup that failed. Return null only for a missing key. */
data object Unavailable
