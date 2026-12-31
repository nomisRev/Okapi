package impl

import arrow.core.raise.recover
import arrow.core.raise.withError
import bindings.crypto.Operations
import dev.whyoleg.cryptography.algorithms.SHA256
import http.*
import http.jwt.Jwks
import http.wasi.crypto.WasiCrypto
import http.wasi.wasiClient
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.JwtVerifier
import io.github.nomisrev.jwt.KeySource
import kotlin.time.Duration.Companion.seconds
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

private inline fun <reified C> verifier(keys: KeySource, algorithms: Set<Algorithm>, type: String?) =
    Jwt.verifier<C>(
        keys, issuers = ["https://issuer.example"], audiences = ["wasi-demo"],
        algorithms = algorithms, type = type,
    )

private val diagnostic by lazy { configuredKey?.let { verifier<JsonObject>(it, it.algorithms, type = null) } }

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
private val refusal: Output<Refusal> = oneOf(Refusal.entries.map { case(it.status, fixed(it)) }) { it.ordinal }

@Serializable
private class Access(val sub: String, val scope: String = "") {
    // RFC 8693, 4.2. The scope claim is a space-separated string.
    val scopes: Set<String> get() = scope.split(' ').filterTo(mutableSetOf()) { it.isNotEmpty() }
}

// RFC 9068, 2.1. Only access tokens are eligible to authorize a request.
private fun accessTokens(keys: KeySource, algorithms: Set<Algorithm>) =
    verifier<Access>(keys, algorithms, type = "at+jwt").require("sub") { it.sub.isNotEmpty() }

private val oauth = Security.oauth2(clientCredentials("https://issuer.example/token"))

private fun me(path: String, configure: () -> JwtVerifier<Access>?): Route {
    val verifier by lazy(configure)
    val authentication = Authentication(
        oauth, granted = { it.scopes }, unauthenticated = { Refusal.Unauthorized }, insufficient = { Refusal.Forbidden },
    ) { token ->
        val trusted = verifier ?: raise(Refusal.Unavailable)
        withError({ problem: JwtProblem ->
            if (problem is JwtProblem.KeysUnavailable) Refusal.Unavailable else Refusal.Unauthorized
        }) { trusted.verify(token) }
    }
    return Endpoint(Method.GET, path, ok(text()), refusal).secured(oauth, "profile")
        .server(authentication) { it.sub }
}

internal val meRoute = me("me") { configuredKey?.let { accessTokens(it, it.algorithms) } }

internal val jwksRoute = me("me/jwks") {
    loopback("JWKS_PORT")?.let { issuer ->
        // Let Jwks report an unavailable issuer before the demo's two-second request timeout.
        val keys = Jwks(wasiClient(issuer), path = "jwks.json", timeout = 1.seconds)
        accessTokens(keys, [Algorithm.ES256, Algorithm.RS256])
    }
}
