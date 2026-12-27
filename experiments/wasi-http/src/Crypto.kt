package impl

import arrow.core.raise.recover
import bindings.Environment
import bindings.crypto.Operations
import dev.whyoleg.cryptography.CryptographySystem
import dev.whyoleg.cryptography.algorithms.SHA256
import http.*
import http.wasi.crypto.WasiCrypto
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.Key
import kotlinx.io.bytestring.ByteString
import kotlinx.serialization.json.JsonObject

private val provider = WasiCrypto(Operations::sha256, Operations::validP256Key, Operations::verifyEs256)
    .also { CryptographySystem.setDefaultProvider(it) }

internal val digestRoute = Endpoint(Method.POST, "sha256", ok(bytes())) { bytes().limit(LIMIT.toLong()) }
    .server { ByteString(provider.get(SHA256).hasher().hash(it.toByteArray())) }

// The host supplies the public key. The token can never select a remote key source.
private val verifier by lazy {
    Environment.getEnvironment().toMap()["VERIFY_JWK"]?.let { jwk ->
        Jwt.verifier<JsonObject>(
            Key.jwk(jwk), issuers = ["https://issuer.example"], audiences = ["wasi-demo"],
            algorithms = [Algorithm.ES256],
        )
    }
}

internal val verifyRoute = Endpoint(Method.POST, "verify", ok(text())) { text().limit(LIMIT.toLong()) }
    .server { token ->
        val trusted = verifier
        if (trusted == null) "unconfigured" else recover({
            trusted.verify(token)
            "valid"
        }) { "invalid" }
    }
