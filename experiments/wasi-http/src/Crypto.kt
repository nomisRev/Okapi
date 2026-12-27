package impl

import arrow.core.raise.recover
import arrow.core.raise.withError
import bindings.crypto.Operations
import dev.whyoleg.cryptography.algorithms.SHA256
import http.*
import http.wasi.crypto.WasiCrypto
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import kotlinx.io.bytestring.ByteString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

internal val provider = WasiCrypto(
    Operations::sha256, Operations::validP256Key, Operations::verifyEs256,
    Operations::validRsaKey, Operations::verifyRs256,
).install()

internal val digestRoute = Endpoint(Method.POST, "sha256", ok(bytes())) { bytes().limit(LIMIT.toLong()) }
    .server { ByteString(provider.get(SHA256).hasher().hash(it.toByteArray())) }

private val configuredKey by lazy { trustedKey(provider) }

private inline fun <reified C> verifier(type: String?) = configuredKey?.let { key ->
    Jwt.verifier<C>(
        key, issuers = ["https://issuer.example"], audiences = ["wasi-demo"],
        algorithms = key.algorithms, type = type,
    )
}

private val diagnostic by lazy { verifier<JsonObject>(type = null) }

internal val verifyRoute = Endpoint(Method.POST, "verify", ok(text())) { text().limit(LIMIT.toLong()) }
    .server { token ->
        val trusted = diagnostic
        if (trusted == null) "unconfigured" else recover({
            trusted.verify(token)
            "valid"
        }) { "invalid" }
    }

private enum class Refusal(val status: Status) {
    Unauthorized(Status.Unauthorized), Forbidden(Status.Forbidden), Unavailable(Status.ServiceUnavailable)
}

@OptIn(GeneratedApi::class)
private val refusal: Output<Refusal> = oneOf(Refusal.entries.map { only(case(it.status), it) }) { it.ordinal }

@Serializable
private class Access(val sub: String, val scope: String = "") {
    // RFC 8693, 4.2. The scope claim is a space-separated string.
    val scopes: Set<String> get() = scope.split(' ').filterTo(mutableSetOf()) { it.isNotEmpty() }
}

// RFC 9068, 2.1. Only access tokens are eligible to authorize a request.
private val accessTokens by lazy { verifier<Access>(type = "at+jwt")?.require("sub") { it.sub.isNotEmpty() } }
private val oauth = Security.oauth2(clientCredentials("https://issuer.example/token"))
private val authentication = Authentication(
    oauth, granted = { it.scopes }, unauthenticated = { Refusal.Unauthorized }, insufficient = { Refusal.Forbidden },
) { token ->
    val trusted = accessTokens ?: raise(Refusal.Unavailable)
    withError({ _: JwtProblem -> Refusal.Unauthorized }) { trusted.verify(token) }
}

internal val meRoute = Endpoint(Method.GET, "me", ok(text()), refusal).secured(oauth, "profile")
    .server(authentication) { it.sub }
