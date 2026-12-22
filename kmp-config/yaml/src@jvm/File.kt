package io.github.nomisrev.config

import arrow.core.raise.Raise
import java.nio.file.Path

context(_: Raise<Problems>)
fun yaml(path: Path): Source = file(path) { text, name -> yaml(text, name) }
