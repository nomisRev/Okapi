package io.github.nomisrev.config

import arrow.core.nonEmptyListOf
import arrow.core.raise.Raise
import arrow.core.raise.context.raise

/** Accept --KEY=value and --KEY value. Later arguments for the same key win. */
context(_: Raise<Problems>)
fun arguments(args: Array<String>): Source {
    val values = mutableMapOf<String, String>()
    var index = 0
    while (index < args.size) {
        val token = args[index++]
        val key = token.removePrefix("--").substringBefore('=')
        if (!token.startsWith("--") || key.isBlank()) raise(nonEmptyListOf(Problem.Malformed("arguments")))
        values[key] = when {
            '=' in token -> token.substringAfter('=')
            index < args.size && !args[index].startsWith("--") -> args[index++]
            else -> raise(nonEmptyListOf(Problem.Malformed("arguments")))
        }
    }
    return source("arguments", values)
}

/** One assignment per line. Quotes are literal delimiters. No shell expansion or escape processing. */
context(_: Raise<Problems>)
fun dotenv(text: String, name: String = ".env"): Source {
    val values = mutableMapOf<String, String>()
    text.lineSequence().forEachIndexed { index, raw ->
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith('#')) return@forEachIndexed
        val key = line.substringBefore('=').trim()
        if ('=' !in line || key.isEmpty()) raise(nonEmptyListOf(Problem.Malformed(name, index + 1)))
        val value = line.substringAfter('=').trim()
        val quote = value.firstOrNull()
        values[key] = if (quote == '"' || quote == '\'') {
            if (value.length < 2 || value.last() != quote) raise(nonEmptyListOf(Problem.Malformed(name, index + 1)))
            value.substring(1, value.lastIndex)
        } else value
    }
    return source(name, values)
}
