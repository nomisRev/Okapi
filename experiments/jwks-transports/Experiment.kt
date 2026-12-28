package impl

import bindings.Environment
import http.*
import http.wasi.wasiClient
import io.github.nomisrev.jwt.coordinated
import kotlinx.serialization.json.Json
import wasi.runWasi

private val environment by lazy { Environment.getEnvironment().toMap() }

internal val jwksRoute = makeRoute(when (environment.getValue("MODE")) {
    "local" -> null
    "http" -> {
        val endpoint = Endpoint(Method.POST, "slot", ok(text().limit(2_000_000L))) { text().limit(2_000_000L) }
        val send by lazy {
            endpoint.client(wasiClient(checkNotNull(loopback("UPSTREAM_PORT")), maxBodyBytes = 2_000_000))
        }
        coordinated { Json.decodeFromString(send(Json.encodeToString(it))) }
    }
    // EXTRA_TRANSPORT
    else -> error("Unknown mode")
})

// Allow the embedded host to call the same secured route without an inbound HTTP server.
@OptIn(kotlin.wasm.ExperimentalWasmInterop::class)
@kotlin.wasm.WasmExport("probe")
fun probe(): Int = runWasi {
    val token = environment.getValue("TOKEN")
    routes(jwksRoute)(Request(Method.GET, ["me", "jwks"], headers = ["Authorization" to "Bearer $token"])).status.code
}
