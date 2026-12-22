package io.github.nomisrev.config

import arrow.core.nonEmptyListOf
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlException
import com.charleskorn.kaml.YamlList
import com.charleskorn.kaml.YamlMap
import com.charleskorn.kaml.YamlNode
import com.charleskorn.kaml.YamlNull
import com.charleskorn.kaml.YamlScalar
import com.charleskorn.kaml.YamlTaggedNode

context(_: Raise<Problems>)
fun yaml(text: String, name: String = "yaml"): Source {
    val root = try {
        Yaml.default.parseToYamlNode(text)
    } catch (e: YamlException) {
        raise(nonEmptyListOf(Problem.Malformed(name, e.line)))
    }
    return document(name, root.input())
}

// YAML 1.2.2, 3.2.1.1. Preserve the mapping, sequence and scalar node kinds.
private fun YamlNode.input(): Input = when (this) {
    is YamlNull -> Input.Null
    is YamlScalar -> Input.Text(content)
    is YamlList -> Input.Items(items.map { it.input() })
    is YamlMap -> Input.Record(entries.entries.associate { (key, value) -> key.content to value.input() })
    is YamlTaggedNode -> innerNode.input()
}
