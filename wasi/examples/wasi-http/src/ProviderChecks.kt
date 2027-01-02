package impl

import dev.whyoleg.cryptography.BinarySize.Companion.bits
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.*
import io.github.nomisrev.jwt.ES256_JWK
import io.github.nomisrev.jwt.ES256_TOKEN
import io.github.nomisrev.jwt.RS256_JWK
import io.github.nomisrev.jwt.RS256_TOKEN
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.*

// Exercise the real component imports, including cases the JWT layer rejects before calling the provider.
internal fun checkProvider(provider: CryptographyProvider) {
    check(provider === CryptographyProvider.Default)
    checkRsa(provider)
    check(provider.getOrNull(SHA384) == null)
    val ec = provider.get(ECDSA)
    refuses<UnsupportedOperationException> { ec.keyPairGenerator(EC.Curve.P256) }
    refuses<UnsupportedOperationException> { ec.privateKeyDecoder(EC.Curve.P256) }
    refuses<IllegalArgumentException> { ec.publicKeyDecoder(EC.Curve.P384) }

    val decoder = ec.publicKeyDecoder(EC.Curve.P256)
    fun decode(jwk: String) = decoder.decodeFromByteArrayBlocking(EC.PublicKey.Format.JWK, jwk.encodeToByteArray())
    val public = Json.parseToJsonElement(ES256_JWK).jsonObject
    val encoding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    val zero = JsonPrimitive(encoding.encode(ByteArray(32)))
    refuses<IllegalArgumentException> { decode(JsonObject(public - "x").toString()) }
    refuses<IllegalArgumentException> { decode(JsonObject(public + ("d" to zero)).toString()) }
    refuses<IllegalArgumentException> { decode(JsonObject(public + ("x" to zero)).toString()) }

    val key = decode(ES256_JWK)
    refuses<IllegalArgumentException> { key.signatureVerifier(SHA384, ECDSA.SignatureFormat.RAW) }
    refuses<IllegalArgumentException> { key.signatureVerifier(SHA256, ECDSA.SignatureFormat.DER) }
    key.signatureVerifier(SHA256, ECDSA.SignatureFormat.RAW).createVerifyFunction().use { verifier ->
        val signature = encoding.decode(ES256_TOKEN.substringAfterLast('.'))
        verifier.update(ES256_TOKEN.substringBeforeLast('.').encodeToByteArray())
        refuses<IllegalArgumentException> { verifier.tryVerify(signature, -1, 63) }
        check(verifier.tryVerify(byteArrayOf(0) + signature, 1, 65))
        check(!verifier.tryVerify(signature, 0, 63))
    }

    val hasher = provider.get(SHA256).hasher()
    val hash = hasher.createHashFunction()
    hash.use {
        val half = ByteArray(32768)
        hash.update(half)
        hash.update(half)
        refuses<IllegalArgumentException> { hash.update(byteArrayOf(0)) }
        // SHA-256 of 65536 zero bytes, computed independently with Python hashlib.
        check(hash.hashToByteArray().toHexString() == "de2f256064a0af797747c2b97505dc0b9f3df0de4f489eac731c23ae9ca9cc31")
        hash.update(half)
        hash.reset()
        check(hash.hashToByteArray().contentEquals(hasher.hashBlocking(ByteArray(0))))
    }
    refuses<IllegalStateException> { hash.update(byteArrayOf(0)) }
}

@OptIn(DelicateCryptographyApi::class)
private fun checkRsa(provider: CryptographyProvider) {
    check(provider.getOrNull(RSA.PSS) == null)
    check(provider.getOrNull(RSA.OAEP) == null)
    val rsa = provider.get(RSA.PKCS1)
    refuses<UnsupportedOperationException> { rsa.keyPairGenerator(2048.bits, SHA256) }
    refuses<UnsupportedOperationException> { rsa.privateKeyDecoder(SHA256) }
    refuses<IllegalArgumentException> { rsa.publicKeyDecoder(SHA384) }
    val decoder = rsa.publicKeyDecoder(SHA256)
    fun decode(jwk: JsonObject) = decoder.decodeFromByteArrayBlocking(RSA.PublicKey.Format.JWK, jwk.toString().encodeToByteArray())
    val public = Json.parseToJsonElement(RS256_JWK).jsonObject
    val encoding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    val modulus = encoding.decode(public.getValue("n").jsonPrimitive.content)
    fun invalid(name: String, value: String) {
        refuses<IllegalArgumentException> { decode(JsonObject(public + (name to JsonPrimitive(value)))) }
    }
    refuses<IllegalArgumentException> { decode(JsonObject(public - "e")) }
    invalid("n", encoding.encode(byteArrayOf(0) + modulus))
    invalid("n", encoding.encode(modulus.copyOf().also { it[0] = 0x7f })) // 2047 bits in 256 bytes.
    invalid("e", "AQ")
    invalid("e", "AAEAAQ")
    invalid("e", "AQAB=")
    invalid("d", "AQ")

    val key = decode(public)
    refuses<UnsupportedOperationException> { key.encryptor() }
    key.signatureVerifier().createVerifyFunction().use { verifier ->
        val signature = encoding.decode(RS256_TOKEN.substringAfterLast('.'))
        val message = RS256_TOKEN.substringBeforeLast('.').encodeToByteArray()
        verifier.update(message)
        check(!verifier.tryVerify(signature, 0, signature.size - 1))
        verifier.update(message, 0, 10)
        verifier.update(message, 10, message.size)
        check(verifier.tryVerify(byteArrayOf(0) + signature, 1, signature.size + 1))
        check(!verifier.tryVerify(signature, 0, signature.size))
    }
}

private inline fun <reified E : Exception> refuses(block: () -> Any?) {
    val result = try {
        block()
    } catch (e: Exception) {
        if (e is E) return
        throw e
    }
    error("Expected ${E::class.simpleName} but received $result")
}
