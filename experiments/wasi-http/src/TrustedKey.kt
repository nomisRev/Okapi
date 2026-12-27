package impl

import bindings.Environment
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.*
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Key

// RFC 8725, 3.1. The host chooses one key and its algorithm before reading the token.
internal fun trustedKey(provider: CryptographyProvider): Key? {
    val jwk = Environment.getEnvironment().toMap()["VERIFY_JWK"] ?: return null
    return try {
        val key = Key.jwk(jwk)
        // Key.jwk defers the provider import. Check the original public key now
        // so an unusable host configuration gives 503 for a supplied credential.
        val bytes = jwk.encodeToByteArray()
        val _ = when (key.algorithms.singleOrNull()) {
            Algorithm.ES256 -> provider.get(ECDSA).publicKeyDecoder(EC.Curve.P256)
                .decodeFromByteArrayBlocking(EC.PublicKey.Format.JWK, bytes)
            Algorithm.RS256 -> provider.get(RSA.PKCS1).publicKeyDecoder(SHA256)
                .decodeFromByteArrayBlocking(RSA.PublicKey.Format.JWK, bytes)
            else -> return null
        }
        key
    } catch (_: IllegalArgumentException) {
        null
    }
}
