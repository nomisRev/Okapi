package config

import arrow.core.raise.context.raise
import arrow.core.raise.recover
import http.Port
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private data class Server(val port: Port, val drain: Duration)
private data class App(val server: Server, val token: Secret)

private val port = Decoder("port in 1..65535") { it.toIntOrNull()?.takeIf(Port::valid)?.let(::Port) }
private val drain = Decoder("finite non-negative duration") { text ->
    Duration.parseOrNull(text)?.takeIf { it.isFinite() && !it.isNegative() }
}

private val server = config(
    port("PORT").default(Port(8080)),
    drain("DRAIN").default(1.seconds),
    ::Server,
)
private val app = config(server, secret("TOKEN").required(), ::App)

private fun source(name: String, vararg entries: Pair<String, String>): Source {
    val values = mapOf(*entries)
    return Source(name) { values[it] }
}

private fun <A> Config<A>.success(first: Source, vararg rest: Source): Loaded<A> =
    recover({ load(first, *rest) }) { errors: Problems -> fail(errors.toString()) }

private fun Config<*>.failure(first: Source, vararg rest: Source): Problems =
    recover({
        load(first, *rest)
        fail("Expected a configuration error")
    }) { errors: Problems -> errors }

class ConfigTest {
    @Test fun description() {
        assertEquals(
            listOf(
                Field("PORT", "port in 1..65535", Presence.Defaulted),
                Field("DRAIN", "finite non-negative duration", Presence.Defaulted),
                Field("TOKEN", "non-empty secret", Presence.Required),
            ),
            app.fields,
        )
    }

    @Test fun eachKeyCanComeFromADifferentSource() {
        val env = source("env", "PORT" to "443")
        val file = source("file", "PORT" to "bad", "DRAIN" to "2s")
        val loaded = server.success(env, file)
        assertEquals(Server(Port(443), 2.seconds), loaded.value)
        assertEquals(listOf("env", "file"), loaded.origins.map { it.source })
        assertEquals(Server(Port(8080), 1.seconds), server.success(source("empty")).value)
    }

    @Test fun mapKeepsTheDescriptionAndOriginsAndRunsOnlyOnSuccess() {
        var calls = 0
        val endpoint = server.map {
            calls++
            "localhost:${it.port}"
        }
        assertEquals(server.fields, endpoint.fields)
        endpoint.failure(source("env", "PORT" to "bad"))
        assertEquals(0, calls)
        val loaded = endpoint.success(source("env", "PORT" to "8081"))
        assertEquals("localhost:8081", loaded.value)
        assertEquals(listOf("env", null), loaded.origins.map { it.source })
        assertEquals(1, calls)
    }

    @Test fun invalidOverridesAndMissingKeysAreReportedTogether() {
        val env = source("env", "PORT" to "0", "DRAIN" to "-1s")
        val file = Source("file") { key ->
            if (key != "TOKEN") fail("Looked past a present value for $key")
            null
        }
        assertEquals(
            listOf<Problem>(
                Problem.Invalid("PORT", "env", "port in 1..65535"),
                Problem.Invalid("DRAIN", "env", "finite non-negative duration"),
                Problem.Missing("TOKEN", listOf("env", "file")),
            ),
            app.failure(env, file).toList(),
        )
    }

    @Test fun permissionFailureDoesNotSelectAFallback() {
        val denied = Source("env") { raise(Unavailable) }
        val file = source("file", "PORT" to "443")
        assertEquals(Problem.Unreadable("PORT", "env"), port("PORT").default(Port(80)).failure(denied, file).single())
    }

    @Test fun optionalOnlyAcceptsAbsence() {
        val optional = port("PORT").optional()
        assertEquals(null, optional.success(source("env")).value)
        for (text in listOf("", "typo", "65536")) {
            assertEquals(Problem.Invalid("PORT", "env", port.expected), optional.failure(source("env", "PORT" to text)).single())
        }
    }

    @Test fun valuesStayOutOfDiagnosticsAndSecretsStayOutOfDataClassStrings() {
        val marker = "sensitive-marker"
        val loaded = app.success(source("env", "TOKEN" to marker))
        assertEquals(marker, loaded.value.token.reveal())
        assertFalse(marker in loaded.value.toString())
        assertFalse(marker in loaded.origins.toString())
        assertFalse(marker in app.failure(source("env", "PORT" to marker)).toString())
    }
}
