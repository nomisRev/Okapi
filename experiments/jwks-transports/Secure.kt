package impl

import bindings.Environment
import http.*
import http.wasi.wasiClient
import io.github.nomisrev.jwt.coordinated
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json

// The host supplies the endpoint, the deployment binding and the TLS identity.
// Only the test issuer uses plain HTTP, on a separate port.
private val config = Environment.getEnvironment().toMap()
private val deployment = config.getValue("DEPLOYMENT").also { require(it == "east" || it == "west") }
private val port = config.getValue("CACHE_PORT").toInt().also { require(it in 1..65535) }
private val client = wasiClient(Origin("https://127.0.0.1:$port"), maxBodyBytes = 2_000_000)
private val exchange = Endpoint(Method.POST, "slot/$deployment", ok(text().limit(2_000_000L))) {
    text().limit(2_000_000L)
}.client(client)

internal val jwksRoute = makeRoute(coordinated("$deployment/https://issuer.example") { command ->
    val answer = withTimeoutOrNull(750) { exchange(Json.encodeToString(command)) }
    Json.decodeFromString(checkNotNull(answer))
})
