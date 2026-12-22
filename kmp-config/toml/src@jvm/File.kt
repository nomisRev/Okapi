package io.github.nomisrev.config

import arrow.core.raise.Raise
import java.nio.file.Path

context(_: Raise<Problems>)
fun toml(path: Path): Source = file(path) { text, name -> toml(text, name) }
