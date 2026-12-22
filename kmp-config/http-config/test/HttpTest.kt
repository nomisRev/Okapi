package http.config

import http.Origin
import http.Port
import io.github.nomisrev.config.ConfigException
import io.github.nomisrev.config.config
import io.github.nomisrev.config.list
import io.github.nomisrev.config.source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class HttpTest {
    @Test fun serverSettingsUseHttpDomainTypes() {
        data class Server(val port: Port, val allowed: List<Origin>)
        val server = config(port("PORT").default(Port(8080)), list(origin, "ALLOWED").required(), ::Server)
        val local = source("env", mapOf("ALLOWED" to "https://example.org, http://localhost:3000"))
        assertEquals(Server(Port(8080), listOf(Origin("https://example.org"), Origin("http://localhost:3000"))), server.loadOrThrow(local))
        val bad = source("env", mapOf("PORT" to "65536", "ALLOWED" to "https://example.org/path"))
        assertEquals(2, assertFailsWith<ConfigException> { server.loadOrThrow(bad) }.problems.size)
    }
}
