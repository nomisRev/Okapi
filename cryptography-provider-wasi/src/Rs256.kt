@file:OptIn(dev.whyoleg.cryptography.CryptographyProviderApi::class)

package http.wasi.crypto

import dev.whyoleg.cryptography.BinarySize
import dev.whyoleg.cryptography.CryptographyAlgorithmId
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.Digest
import dev.whyoleg.cryptography.algorithms.RSA
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.bigint.BigInt
import dev.whyoleg.cryptography.materials.Decoder
import dev.whyoleg.cryptography.operations.SignatureVerifier
import kotlinx.serialization.json.*

internal class Rs256(
    private val validKey: (List<UByte>, List<UByte>) -> Boolean,
    private val verify: (List<UByte>, List<UByte>, List<UByte>, List<UByte>) -> Boolean,
) : RSA.PKCS1, Decoder<RSA.PublicKey.Format, RSA.PKCS1.PublicKey> {
    override fun keyPairGenerator(keySize: BinarySize, digest: CryptographyAlgorithmId<Digest>, publicExponent: BigInt): Nothing =
        throw UnsupportedOperationException("Verification only")

    override fun privateKeyDecoder(digest: CryptographyAlgorithmId<Digest>): Nothing =
        throw UnsupportedOperationException("Verification only")

    override fun publicKeyDecoder(digest: CryptographyAlgorithmId<Digest>): Decoder<RSA.PublicKey.Format, RSA.PKCS1.PublicKey> {
        require(digest == SHA256)
        return this
    }

    override fun decodeFromByteArrayBlocking(format: RSA.PublicKey.Format, bytes: ByteArray): RSA.PKCS1.PublicKey {
        require(format == RSA.PublicKey.Format.JWK)
        val jwk = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
        // RFC 7518, 6.3.2. Accept public keys only.
        require(jwk["kty"] == JsonPrimitive("RSA"))
        require("d" !in jwk && "p" !in jwk && "q" !in jwk && "dp" !in jwk && "dq" !in jwk && "qi" !in jwk && "oth" !in jwk)
        // RFC 7518, 2 and 6.3.1. Base64urlUInt uses the fewest octets in big-endian order.
        fun integer(name: String, size: IntRange): List<UByte> {
            val value = jwk.octets(name, size)
            require(value.first() != 0.toByte())
            return value.map { it.toUByte() }
        }
        // RFC 7518, 3.3. The backend checks the exact bit length and RustCrypto's exponent limit.
        val n = integer("n", 256..1024)
        val e = integer("e", 1..5)
        require(validKey(n, e)) { "Invalid RSA public key" }
        val encoded = bytes.copyOf()
        return object : RSA.PKCS1.PublicKey {
            override fun encodeToByteArrayBlocking(format: RSA.PublicKey.Format): ByteArray {
                require(format == RSA.PublicKey.Format.JWK)
                return encoded.copyOf()
            }

            // RFC 8017, 8.2.2. A signature has the same length in octets as the modulus.
            override fun signatureVerifier(): SignatureVerifier =
                verifier(n.size) { message, signature -> verify(n, e, message, signature) }

            @DelicateCryptographyApi
            override fun encryptor(): Nothing = throw UnsupportedOperationException("Verification only")
        }
    }
}
