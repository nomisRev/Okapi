package io.github.nomisrev.config

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.getenv

@OptIn(ExperimentalForeignApi::class)
actual fun environment(): Source = Source("environment") { key -> getenv(key)?.toKString() }
