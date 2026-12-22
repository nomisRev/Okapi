package io.github.nomisrev.config

import arrow.core.raise.context.raise
import arrow.core.raise.recover
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private enum class Mode { Read, Write }
private data class Database(val host: String, val size: Int, val token: Secret, val mode: Mode)
private val database = config(
    string("HOST").described("Database host").required(),
    int("SIZE").validate("positive") { it > 0 }.default(10),
    secret("TOKEN").required(),
    enum<Mode>("MODE").optional().map { it ?: Mode.Read },
    ::Database,
)
private val empty = source("empty", emptyMap())

class ConfigTest {
    @Test fun nestedFailuresAccumulateAndDoNotBuild() {
        val both = config(database.prefixed("A"), database.prefixed("B")) { _, _ -> fail("built") }
        val env = source("env", mapOf("A_SIZE" to "0", "B_TOKEN" to "", "B_HOST" to "local"))
        val file = source("file", mapOf("A_SIZE" to "1", "B_TOKEN" to "secret", "B_MODE" to "invalid"))
        val errors = assertFailsWith<ConfigException> { both.loadOrThrow(env overrides file) }.problems
        assertEquals(
            listOf<Problem>(
                Problem.Missing("A_HOST", listOf("env", "file")),
                Problem.Invalid("A_SIZE", "env", "positive"),
                Problem.Missing("A_TOKEN", listOf("env", "file")),
                Problem.Invalid("B_TOKEN", "env", "non-empty secret"),
                Problem.Invalid("B_MODE", "file", "Read or Write"),
            ),
            errors.toList(),
        )
    }

    @Test fun reusePreservesDocumentationAndReportsTheSourcePerKey() {
        val config = database.prefixed("PRIMARY").prefixed("APP")
        val prefix = "APP_PRIMARY_"
        assertEquals(listOf("HOST", "SIZE", "TOKEN", "MODE").map { prefix + it }, config.fields.map { it.key })
        assertTrue(config.help().contains("Database host"))
        assertTrue(config.help().contains("positive"))
        assertEquals("HOST=\n# SIZE=\nTOKEN=\n# MODE=", database.envTemplate())
        val marker = "sensitive-marker"
        val loaded = recover({
            val env = source("env", mapOf(prefix + "TOKEN" to marker))
            config.load(env overrides dotenv("APP_PRIMARY_HOST=localhost"))
        }) { errors: Problems -> fail(errors.report()) }
        assertEquals("localhost", loaded.value.host)
        assertEquals(10, loaded.value.size)
        assertEquals(Mode.Read, loaded.value.mode)
        assertEquals(marker, loaded.value.token.reveal())
        assertEquals(listOf(".env", null, "env", null), loaded.origins.map { it.source })
        assertEquals(config.fields.map { it.key }, loaded.origins.map { it.key })
        assertTrue("APP_PRIMARY_SIZE  default" in loaded.explain())
        assertTrue("APP_PRIMARY_MODE  absent" in loaded.explain())
        assertFalse(marker in loaded.value.toString() + loaded.explain() + loaded.origins)
        assertFalse(marker in secret("KEY").default(Secret(marker)).help())
    }

    @Test fun onlyAbsenceSelectsAFallback() {
        val denied = Source("env") { raise(Unavailable) }
        val trap = Source("trap") { fail("unexpected lookup") }
        val config = int("SIZE").default(1)
        val errors = assertFailsWith<ConfigException> { config.loadOrThrow(denied overrides trap) }.problems
        assertEquals(Problem.Unreadable("SIZE", "env"), errors.single())
        assertEquals(1, config.loadOrThrow(empty))
        assertEquals(null, int("SIZE").optional().loadOrThrow(empty))
        val marker = "sensitive-marker"
        val bad = source("env", mapOf("SIZE" to marker))
        val error = assertFailsWith<ConfigException> { int("SIZE").optional().loadOrThrow(bad overrides trap) }
        assertFalse(marker in error.toString() + error.problems)
        assertEquals("", string("KEY").required().loadOrThrow(Source("env") { "" } overrides trap))
    }

    @Test fun primitivesAndListsUseTheSameDecoders() {
        data class Values(val enabled: Boolean, val timeout: Duration, val ids: List<Long>)
        val config = config(boolean("ON").required(), duration("WAIT").required(), list(long, "IDS").required(), ::Values)
        val input = source("env", mapOf("ON" to "true", "WAIT" to "2s", "IDS" to "1, 2,1"))
        assertEquals(Values(true, 2.seconds, listOf(1L, 2L, 1L)), config.loadOrThrow(input))
        val bad = source("env", mapOf("ON" to "tru", "WAIT" to ".", "IDS" to "1,bad"))
        assertEquals(3, assertFailsWith<ConfigException> { config.loadOrThrow(bad) }.problems.size)
    }

    @Test fun invalidDefaultsFailWhenDeclared() {
        assertFailsWith<IllegalArgumentException> { int("N").validate("positive") { it > 0 }.default(0) }
    }

    @Test fun processEnvironmentCanBeOverriddenOnEveryHost() {
        val env = source("test", mapOf("KEY" to "ok")) overrides environment()
        assertEquals("ok", string("KEY").required().loadOrThrow(env))
        assertEquals(null, string("TYPED_HTTP_TEST_MISSING_2CE19").optional().loadOrThrow(environment()))
    }
}
