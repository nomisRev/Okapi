package io.github.nomisrev.config

import arrow.core.nonEmptyListOf
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

actual fun environment(): Source = Source("environment") { key ->
    try {
        System.getenv(key)
    } catch (_: SecurityException) {
        raise(Unavailable)
    }
}

fun systemProperties(): Source = Source("system properties") { key ->
    try {
        System.getProperty(key)
    } catch (_: SecurityException) {
        raise(Unavailable)
    }
}

/** Read an explicitly requested UTF-8 document once and pass its contents and filename to the parser. */
context(_: Raise<Problems>)
inline fun file(path: Path, parse: (String, String) -> Source): Source {
    val name = path.toString()
    val text = try {
        Files.readString(path)
    } catch (_: IOException) {
        raise(nonEmptyListOf(Problem.UnavailableSource(name)))
    } catch (_: SecurityException) {
        raise(nonEmptyListOf(Problem.UnavailableSource(name)))
    }
    return parse(text, name)
}

context(_: Raise<Problems>)
fun dotenv(path: Path): Source = file(path) { text, name -> dotenv(text, name) }

/** One UTF-8 file per named key. Preserve its contents, including any final newline. */
fun mountedSecrets(directory: Path): Source = Source("mounted secrets") { key ->
    if (key.isEmpty() || key == "." || key == ".." || '/' in key || '\\' in key || ':' in key || '\u0000' in key) {
        raise(Unavailable)
    }
    try {
        Files.readString(directory.resolve(key))
    } catch (_: NoSuchFileException) {
        null
    } catch (_: IOException) {
        raise(Unavailable)
    } catch (_: SecurityException) {
        raise(Unavailable)
    }
}
