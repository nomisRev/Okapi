@file:OptIn(dev.whyoleg.cryptography.CryptographyProviderApi::class)

package http.wasi.crypto

import dev.whyoleg.cryptography.*
import dev.whyoleg.cryptography.algorithms.*
import dev.whyoleg.cryptography.materials.Decoder
import dev.whyoleg.cryptography.operations.*
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.*

/**
 * SHA-256 and ES256 or RS256 verification with public JWKs and raw JWS signatures.
 * The application supplies the WIT imports. Hashing and verification buffer messages up to 64 KiB.
 */
class WasiCrypto(
    private val hash: (List<UByte>) -> List<UByte>,
    private val validPoint: (List<UByte>) -> Boolean,
    private val verifyEs256: (List<UByte>, List<UByte>, List<UByte>) -> Boolean,
    validRsaKey: (List<UByte>, List<UByte>) -> Boolean,
    verifyRs256: (List<UByte>, List<UByte>, List<UByte>, List<UByte>) -> Boolean,
) : CryptographyProvider() {
    override val name = "WASI RustCrypto"

    /** Call once during component initialization, before the first use of [CryptographyProvider.Default]. */
    fun install(): WasiCrypto = apply { CryptographySystem.setDefaultProvider(this) }

    @Suppress("UNCHECKED_CAST")
    override fun <A : CryptographyAlgorithm> getOrNull(identifier: CryptographyAlgorithmId<A>): A? = when (identifier) {
        SHA256 -> sha256 as A
        ECDSA -> ecdsa as A
        RSA.PKCS1 -> rsa as A
        else -> null
    }

    private val rsa = Rs256(validRsaKey, verifyRs256)

    private val sha256 = object : Digest, Hasher {
        override val id = SHA256
        override fun hasher(): Hasher = this
        override fun createHashFunction(): HashFunction = object : Input(), HashFunction {
            override fun hashToByteArray(): ByteArray {
                val digest = hash(take())
                check(digest.size == 32)
                return ByteArray(32) { digest[it].toByte() }
            }

            override fun hashIntoByteArray(destination: ByteArray, destinationOffset: Int): Int {
                hashToByteArray().copyInto(destination, destinationOffset)
                return 32
            }
        }
    }

    private val ecdsa = object : ECDSA, Decoder<EC.PublicKey.Format, ECDSA.PublicKey> {
        override fun keyPairGenerator(curve: EC.Curve): Nothing = throw UnsupportedOperationException("Verification only")
        override fun privateKeyDecoder(curve: EC.Curve): Nothing = throw UnsupportedOperationException("Verification only")

        override fun publicKeyDecoder(curve: EC.Curve): Decoder<EC.PublicKey.Format, ECDSA.PublicKey> {
            require(curve == EC.Curve.P256)
            return this
        }

        override fun decodeFromByteArrayBlocking(format: EC.PublicKey.Format, bytes: ByteArray): ECDSA.PublicKey {
            require(format == EC.PublicKey.Format.JWK)
            val jwk = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
            require(jwk["kty"] == JsonPrimitive("EC") && jwk["crv"] == JsonPrimitive("P-256") && "d" !in jwk)
            // RFC 7518, 6.2.1.2–3. Each P-256 coordinate occupies exactly 32 octets.
            val point = (byteArrayOf(4) + jwk.octets("x", 32..32) + jwk.octets("y", 32..32)).map { it.toUByte() }
            require(validPoint(point)) { "Invalid P-256 public key" }
            return Public(point, bytes.copyOf())
        }
    }

    private inner class Public(val point: List<UByte>, val jwk: ByteArray) : ECDSA.PublicKey {
        override fun encodeToByteArrayBlocking(format: EC.PublicKey.Format): ByteArray {
            require(format == EC.PublicKey.Format.JWK)
            return jwk.copyOf()
        }

        override fun signatureVerifier(
            digest: CryptographyAlgorithmId<Digest>?,
            format: ECDSA.SignatureFormat,
        ): SignatureVerifier {
            require(digest == SHA256 && format == ECDSA.SignatureFormat.RAW)
            // RFC 7518, 3.4. The JWS signature is R followed by S.
            return verifier(64) { message, signature -> verifyEs256(point, message, signature) }
        }
    }
}

// RFC 7515, 2. Bound the unpadded base64url text before decoding it.
internal fun JsonObject.octets(name: String, size: IntRange): ByteArray {
    val text = requireNotNull(this[name]) { "Missing JWK member $name" }.jsonPrimitive
    require(text.isString && text.content.length <= (size.last * 8 + 5) / 6)
    val encoding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    val decoded = encoding.decode(text.content)
    require(decoded.size in size && encoding.encode(decoded) == text.content)
    return decoded
}

internal fun verifier(size: Int, checkSignature: (List<UByte>, List<UByte>) -> Boolean): SignatureVerifier =
    object : SignatureVerifier {
        override fun createVerifyFunction(): VerifyFunction = object : Input(), VerifyFunction {
            override fun verify(signature: ByteArray, startIndex: Int, endIndex: Int) {
                require(tryVerify(signature, startIndex, endIndex)) { "Invalid signature" }
            }

            override fun tryVerify(signature: ByteArray, startIndex: Int, endIndex: Int): Boolean {
                require(startIndex in 0..endIndex && endIndex <= signature.size)
                val message = take()
                if (endIndex - startIndex != size) return false
                return checkSignature(message, List(size) { signature[startIndex + it].toUByte() })
            }
        }
    }

// WIT calls take complete buffers. Bound incremental callers too.
private abstract class Input : UpdateFunction {
    private val data = ArrayList<UByte>()
    private var closed = false

    override fun update(source: ByteArray, startIndex: Int, endIndex: Int) {
        check(!closed)
        require(startIndex in 0..endIndex && endIndex <= source.size)
        require(endIndex - startIndex <= 65536 - data.size)
        for (i in startIndex until endIndex) data.add(source[i].toUByte())
    }

    protected fun take(): List<UByte> {
        check(!closed)
        return data.toList().also { reset() }
    }

    override fun reset() {
        check(!closed)
        data.clear()
    }

    override fun close() {
        closed = true
        data.clear()
    }
}
