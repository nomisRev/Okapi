// SHA-1 is what `RSA-OAEP` is defined with (RFC 7518, 4.3), and AES CBC is authenticated by the HMAC beside it (5.2).
@file:OptIn(DelicateCryptographyApi::class)

package io.github.nomisrev.jwt

import arrow.core.raise.Raise
import arrow.core.raise.ensure
import dev.whyoleg.cryptography.BinarySize.Companion.bits
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.algorithms.HMAC
import dev.whyoleg.cryptography.algorithms.RSA
import dev.whyoleg.cryptography.algorithms.SHA1
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.algorithms.SHA512
import dev.whyoleg.cryptography.operations.Decryptor
import dev.whyoleg.cryptography.random.CryptographyRandom
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.cancellation.CancellationException

private val provider get() = CryptographyProvider.Default

/**
 * How the key of the content of an encrypted token is encrypted for its reader, with the reader's RSA key (RFC 7518, 4.3):
 * RSAES OAEP with SHA-1, which every issuer has, and with SHA-256. `RSA1_5` is not here: its padding tells an attacker who can
 * ask often enough what a token says (RFC 7518, 8.3).
 */
enum class KeyEncryption(val text: String) {
    RsaOaep("RSA-OAEP"),
    RsaOaep256("RSA-OAEP-256"),
    ;

    internal val digest get() = if (this == RsaOaep) SHA1 else SHA256
}

/**
 * How the content of an encrypted token is encrypted, with a key of its own (RFC 7518, 5.1): AES GCM, and AES CBC with an HMAC.
 * The ones with a key of 192 bits are not here: a browser has no AES of 192 bits.
 */
enum class ContentEncryption(val text: String, internal val keyBytes: Int) {
    A128Gcm("A128GCM", 16),
    A256Gcm("A256GCM", 32),
    A128CbcHs256("A128CBC-HS256", 32),
    A256CbcHs512("A256CBC-HS512", 64),
    ;

    internal val gcm: Boolean get() = this == A128Gcm || this == A256Gcm
}

// The members of an RSA key that go to the cryptography of the platform: a browser refuses a key whose `alg` or `use` is not its own.
private val RSA_PUBLIC = ["kty", "n", "e"]
private val RSA_PRIVATE = ["kty", "n", "e", "d", "p", "q", "dp", "dq", "qi"]

private fun JsonObject.only(members: List<String>): ByteArray =
    buildJsonObject { for (member in members) this@only[member]?.let { put(member, it) } }.toString().encodeToByteArray()

private fun requireRsaForEncryption(key: JsonObject, private: Boolean) {
    require(key.string("kty") == "RSA") { "A token is encrypted for an RSA key, and this is a key of the kind ${key.string("kty")}." }
    require(key.string("use").let { it == null || it == "enc" }) { "This key is not one for encryption: its use is ${key.string("use")}." }
    val modulus = try {
        key.string("n")?.let(base64::decode)
    } catch (_: IllegalArgumentException) {
        null
    }
    // "A key of size 2048 bits or larger MUST be used" (RFC 7518, 4.3).
    require(modulus != null && modulus.dropWhile { it == 0.toByte() }.size >= 256) { "An RSA key that a token is encrypted for has 2048 bits or more (RFC 7518, 4.3)." }
    if (private) require(key.string("d") != null) { "This JWK is a public key: a token is decrypted with the private one." }
}

/**
 * The key of a reader of encrypted tokens (RFC 7516): what an issuer encrypts with [jwk], only this key reads. An OpenID provider
 * encrypts an ID token for a client that registered such a key with it.
 *
 * [jwk] is the public key as a JWKS document has it, with `use` `enc` and its `alg`.
 */
class DecryptionKey internal constructor(
    val algorithm: KeyEncryption,
    val kid: String?,
    private val decryptor: Memo<Decryptor>,
    val jwk: JsonObject,
) {
    /**
     * What the compact JWE [token] says: for an encrypted JWT, the signed token inside, which is still to verify.
     *
     * A token that is not five parts with a header is [JwtProblem.Malformed], one that is not encrypted for the algorithm of this
     * key, or with a content encryption that is not known, is [JwtProblem.AlgorithmNotAllowed], and anything else is
     * [JwtProblem.NotDecrypted], without a word on what was wrong: that word is what an attacker asks for (RFC 7516, 11.5).
     * A compressed token (`zip`) is not read: what it grows to is not known before it is read.
     */
    context(raise: Raise<JwtProblem>)
    suspend fun decrypt(token: String): String = raise.decrypted(token)

    private suspend fun Raise<JwtProblem>.decrypted(token: String): String {
        val parts = token.split('.', limit = 6)
        ensure(parts.size == 5) { JwtProblem.Malformed }
        val header = try {
            parser.parseToJsonElement(base64.decode(parts[0]).decodeToString(throwOnInvalidSequence = true)).jsonObject
        } catch (_: IllegalArgumentException) {
            raise(JwtProblem.Malformed)
        } catch (_: CharacterCodingException) {
            raise(JwtProblem.Malformed)
        }
        ensure(header.string("alg") == algorithm.text) { JwtProblem.AlgorithmNotAllowed(header.string("alg") ?: header["alg"]?.toString()) }
        val encryption = ContentEncryption.entries.firstOrNull { it.text == header.string("enc") }
            ?: raise(JwtProblem.AlgorithmNotAllowed(header.string("enc") ?: header["enc"]?.toString()))
        // An extension that must be understood, and this library understands none (RFC 7516, 4.1.13); nor does it decompress (4.1.3).
        ensure("crit" !in header) { JwtProblem.Malformed }
        ensure("zip" !in header) { JwtProblem.AlgorithmNotAllowed("zip " + header["zip"]) }
        val plaintext = try {
            val [encryptedKey, iv, ciphertext, tag] = parts.drop(1).map(base64::decode)
            val key = decryptor.get().decrypt(encryptedKey)
            // The associated data is the header as it was sent, and not as it would be written again (RFC 7516, 5.2, 14).
            opened(encryption, key, iv, ciphertext, tag, parts[0].encodeToByteArray())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // What a browser throws is not an Exception in Wasm: an `OperationError` is a Throwable there.
            null
        }
        return try {
            (plaintext ?: raise(JwtProblem.NotDecrypted)).decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            raise(JwtProblem.Malformed)
        }
    }

    override fun toString(): String = "DecryptionKey(kid=$kid, algorithm=$algorithm)"

    companion object {
        /** A new RSA key of 2048 bits. */
        suspend fun generate(algorithm: KeyEncryption = KeyEncryption.RsaOaep256, kid: String? = null): DecryptionKey {
            val pair = provider.get(RSA.OAEP).keyPairGenerator(2048.bits, algorithm.digest).generateKey()
            val public = parser.parseToJsonElement(pair.publicKey.encodeToByteArray(RSA.PublicKey.Format.JWK).decodeToString()).jsonObject
            return DecryptionKey(algorithm, kid, Memo { pair.privateKey.decryptor() }, published(public, algorithm, kid))
        }

        /**
         * A private RSA key as a JWK. It reads what is encrypted with [algorithm], or else with its `alg`, or else with
         * `RSA-OAEP-256`. It throws [IllegalArgumentException] for a key that is not a private RSA key of 2048 bits or more, and for
         * one whose `use` is not `enc`.
         */
        fun jwk(key: String, algorithm: KeyEncryption? = null): DecryptionKey {
            val parsed = parser.parseToJsonElement(key).jsonObject
            requireRsaForEncryption(parsed, private = true)
            val declared = parsed.string("alg")?.let { alg ->
                requireNotNull(KeyEncryption.entries.firstOrNull { it.text == alg }) { "The algorithm $alg of this key is not RSA-OAEP or RSA-OAEP-256." }
            }
            require(algorithm == null || declared == null || algorithm == declared) { "This key does not read $algorithm: it says ${declared?.text}." }
            val reads = algorithm ?: declared ?: KeyEncryption.RsaOaep256
            val material = parsed.only(RSA_PRIVATE)
            val kid = parsed.string("kid")
            return DecryptionKey(
                reads, kid,
                Memo { provider.get(RSA.OAEP).privateKeyDecoder(reads.digest).decodeFromByteArray(RSA.PrivateKey.Format.JWK, material).decryptor() },
                published(parsed, reads, kid),
            )
        }

        private fun published(public: JsonObject, algorithm: KeyEncryption, kid: String?): JsonObject = buildJsonObject {
            put("kty", "RSA")
            kid?.let { put("kid", it) }
            put("use", "enc")
            put("alg", algorithm.text)
            put("n", public.getValue("n"))
            put("e", public.getValue("e"))
        }
    }
}

/**
 * [plaintext] as a compact JWE that only the reader with the private key of [key] reads (RFC 7516, 5.1): what an issuer does with
 * a token that it signed, and what a test does. [key] is a public RSA key as a JWK, and its `alg` says how the key of the content
 * is encrypted, `RSA-OAEP-256` without one. [contentType] is `JWT` for a token inside (RFC 7519, 5.2).
 */
suspend fun Jwt.encrypt(plaintext: String, key: JsonObject, encryption: ContentEncryption = ContentEncryption.A256Gcm, contentType: String? = "JWT"): String {
    requireRsaForEncryption(key, private = false)
    val algorithm = key.string("alg")?.let { alg ->
        requireNotNull(KeyEncryption.entries.firstOrNull { it.text == alg }) { "The algorithm $alg of this key is not RSA-OAEP or RSA-OAEP-256." }
    } ?: KeyEncryption.RsaOaep256
    val header = buildJsonObject {
        put("alg", algorithm.text)
        put("enc", encryption.text)
        contentType?.let { put("cty", it) }
        key.string("kid")?.let { put("kid", it) }
    }
    val protected = base64.encode(header.toString().encodeToByteArray())
    val contentKey = CryptographyRandom.nextBytes(encryption.keyBytes)
    val iv = CryptographyRandom.nextBytes(if (encryption.gcm) 12 else 16)
    val encryptedKey = provider.get(RSA.OAEP).publicKeyDecoder(algorithm.digest).decodeFromByteArray(RSA.PublicKey.Format.JWK, key.only(RSA_PUBLIC)).encryptor().encrypt(contentKey)
    val [ciphertext, tag] = sealed(encryption, contentKey, iv, plaintext.encodeToByteArray(), protected.encodeToByteArray())
    return [protected, base64.encode(encryptedKey), base64.encode(iv), base64.encode(ciphertext), base64.encode(tag)].joinToString(".")
}

private const val GCM_TAG = 16

private suspend fun sealed(encryption: ContentEncryption, key: ByteArray, iv: ByteArray, plaintext: ByteArray, aad: ByteArray): Pair<ByteArray, ByteArray> {
    if (encryption.gcm) {
        val both = provider.get(AES.GCM).keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, key).cipher().encryptWithIv(iv, plaintext, aad)
        return both.copyOfRange(0, both.size - GCM_TAG) to both.copyOfRange(both.size - GCM_TAG, both.size)
    }
    val half = key.size / 2
    val ciphertext = provider.get(AES.CBC).keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, key.copyOfRange(half, key.size)).cipher().encryptWithIv(iv, plaintext)
    return ciphertext to cbcTag(encryption, key.copyOfRange(0, half), iv, ciphertext, aad)
}

// The content of a JWE, or an exception of any kind when it is not what its key and its tag say.
internal suspend fun opened(encryption: ContentEncryption, key: ByteArray, iv: ByteArray, ciphertext: ByteArray, tag: ByteArray, aad: ByteArray): ByteArray {
    require(key.size == encryption.keyBytes)
    if (encryption.gcm) {
        // An IV of 96 bits and a tag of 128 (RFC 7518, 5.3): a shorter tag is easier to make up.
        require(iv.size == 12 && tag.size == GCM_TAG)
        return provider.get(AES.GCM).keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, key).cipher().decryptWithIv(iv, ciphertext + tag, aad)
    }
    // The first half of the key is of the HMAC and the second of AES, and the tag is compared before anything is decrypted (RFC 7518, 5.2.2.2).
    val half = key.size / 2
    require(iv.size == 16)
    val expected = cbcTag(encryption, key.copyOfRange(0, half), iv, ciphertext, aad)
    var difference = expected.size xor tag.size
    for (index in expected.indices) difference = difference or (expected[index].toInt() xor tag.getOrElse(index) { 0 }.toInt())
    require(difference == 0)
    return provider.get(AES.CBC).keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, key.copyOfRange(half, key.size)).cipher().decryptWithIv(iv, ciphertext)
}

// The first half of the HMAC of the associated data, the IV, the ciphertext and the number of bits of the associated data (RFC 7518, 5.2.2.1).
private suspend fun cbcTag(encryption: ContentEncryption, key: ByteArray, iv: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
    val bits = aad.size.toLong() * 8
    val length = ByteArray(8) { (bits ushr (56 - 8 * it)).toByte() }
    val digest = if (encryption == ContentEncryption.A128CbcHs256) SHA256 else SHA512
    val mac = provider.get(HMAC).keyDecoder(digest).decodeFromByteArray(HMAC.Key.Format.RAW, key).signatureGenerator().generateSignature(aad + iv + ciphertext + length)
    return mac.copyOfRange(0, key.size)
}
