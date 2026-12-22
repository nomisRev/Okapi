package io.github.nomisrev.config

import arrow.core.nonEmptyListOf
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import dev.eav.tomlkt.Toml
import dev.eav.tomlkt.TomlArray
import dev.eav.tomlkt.TomlElement
import dev.eav.tomlkt.TomlLiteral
import dev.eav.tomlkt.TomlNull
import dev.eav.tomlkt.TomlTable

context(_: Raise<Problems>)
fun toml(text: String, name: String = "toml"): Source {
    val root = try {
        Toml.parseToTomlTable(text)
    } catch (_: IllegalArgumentException) {
        raise(nonEmptyListOf(Problem.Malformed(name)))
    }
    return document(name, root.input())
}

// TOML 1.0, Array and Table. Preserve array boundaries and the keys of a table.
private fun TomlElement.input(): Input = when (this) {
    TomlNull -> Input.Null
    is TomlLiteral -> Input.Text(content)
    is TomlArray -> Input.Items(map { it.input() })
    is TomlTable -> Input.Record(mapValues { it.value.input() })
}
