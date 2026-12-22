package io.github.nomisrev.config

import arrow.core.raise.recover
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.fail

class TomlTest {
    @Test fun nestedKeysAndArrays() = recover({
        val db = config(int("SIZE").required(), list(string, "NAMES").required(), ::Pair).prefixed("DB")
        val file = toml("[DB]\nSIZE = 3\nNAMES = [\"a,b\", \"c\"]", "file")
        val loaded = db.load(file)
        assertEquals(3 to listOf("a,b", "c"), loaded.value)
        assertEquals(listOf("file", "file"), loaded.origins.map { it.source })
        val args = arguments(arrayOf("--DB_SIZE=5"))
        assertEquals(5 to listOf("a,b", "c"), db.load(args overrides file).value)
    }) { errors: Problems -> fail(errors.report()) }

    @Test fun syntaxErrorsDoNotEchoValues() {
        val errors = recover({
            toml("TOKEN = [\"marker\"", "file")
            fail("Invalid document accepted")
        }) { problems: Problems -> problems }
        assertEquals("file", assertIs<Problem.Malformed>(errors.single()).source)
        assertFalse("marker" in errors.report())
    }
}
