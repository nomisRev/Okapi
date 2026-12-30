package io.github.nomisrev.jwt

import arrow.core.raise.Raise
import arrow.core.raise.recover
import dev.whyoleg.cryptography.BinarySize.Companion.bits
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDSA
import dev.whyoleg.cryptography.algorithms.EdDSA
import dev.whyoleg.cryptography.algorithms.HMAC
import dev.whyoleg.cryptography.algorithms.RSA
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.algorithms.SHA384
import dev.whyoleg.cryptography.algorithms.SHA512
import dev.whyoleg.cryptography.operations.SignatureGenerator
import dev.whyoleg.cryptography.operations.SignatureVerifier
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64

/** The algorithms of RFC 7518 for signatures, and Ed25519 of RFC 8037. `none` is not one of them. */
enum class Algorithm { HS256, HS384, HS512, RS256, RS384, RS512, PS256, PS384, PS512, ES256, ES384, ES512, EdDSA }

// An Ed25519 key is "EdDSA" in RFC 8037 and "Ed25519" in RFC 9864. A browser writes the second in the keys that it exports.
internal fun algorithm(name: String?): Algorithm? = if (name == "Ed25519") Algorithm.EdDSA else Algorithm.entries.firstOrNull { it.name == name }

private enum class Family { Hmac, RsaPkcs1, RsaPss, Ecdsa, EdDsa }

private val Algorithm.family: Family
    get() = when (name.take(2)) {
        "HS" -> Family.Hmac
        "RS" -> Family.RsaPkcs1
        "PS" -> Family.RsaPss
        "ES" -> Family.Ecdsa
        else -> Family.EdDsa
    }

private val Algorithm.digest
    get() = when (name.takeLast(3)) {
        "256" -> SHA256
        "384" -> SHA384
        else -> SHA512
    }

/** The bytes of the hash, which is also the least that a secret of an HMAC has (RFC 7518, 3.2). */
private val Algorithm.hashSize: Int get() = name.takeLast(3).toInt() / 8

private val curves = mapOf("P-256" to (Algorithm.ES256 to EC.Curve.P256), "P-384" to (Algorithm.ES384 to EC.Curve.P384), "P-521" to (Algorithm.ES512 to EC.Curve.P521))

private val Algorithm.curve: EC.Curve get() = curves.values.first { it.first == this }.second

/** The bytes of a coordinate of the curve of an ECDSA algorithm. A signature is two of them. */
private val Algorithm.coordinateSize: Int
    get() = when (this) {
        Algorithm.ES256 -> 32
        Algorithm.ES384 -> 48
        else -> 66
    }

private const val ED25519_SIZE = 32

private val provider get() = CryptographyProvider.Default
internal val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
internal val parser = Json { ignoreUnknownKeys = true }

internal fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The least bits of an RSA key (RFC 7518, 3.3). */
private const val RSA_BITS = 2048

/**
 * The most bits of an RSA key (RFC 7518, 8.6: "Implementations should set and enforce upper limits on the key sizes they
 * accept"): the JDK refuses more, and no issuer publishes one.
 */
private const val RSA_MAX_BITS = 16384

// A key is made by the cryptography of the platform, and in a browser that is asynchronous.
// So a key is described when it is created, and made when it is first used: creating one does not suspend.
internal class Memo<A : Any>(private val make: suspend () -> A) {
    @Volatile
    private var made: A? = null

    /** Made twice when two callers are first at once, which costs time and nothing else. */
    suspend fun get(): A = made ?: make().also { made = it }
}

// What the members of a key are, by its `kty`. Only these go to the cryptography of the platform:
// a browser refuses a key whose `alg`, `use` or `key_ops` is not what it is asked to do with it.
private val publicMembers = mapOf("RSA" to ["n", "e"], "EC" to ["crv", "x", "y"], "OKP" to ["crv", "x"])
private val privateMembers = mapOf("RSA" to ["d", "p", "q", "dp", "dq", "qi"], "EC" to ["d"], "OKP" to ["d"])

private fun JsonObject.only(members: List<String>): JsonObject = buildJsonObject {
    put("kty", string("kty"))
    for (member in members) this@only[member]?.let { put(member, it) }
}

/** Whether [signature] is the signature of [signed]. */
private typealias Check = suspend (signed: ByteArray, signature: ByteArray) -> Boolean

/** What verifies for one algorithm of a key. A signature of that algorithm and key has [size] bytes. */
internal class Verifying(private val size: Int, make: suspend () -> Check) {
    // A key that the platform refuses, such as an RSA key of more bits than it takes, verifies nothing.
    // That is remembered: it is not made again for every token that names it.
    private val check = Memo { refusedAs({ refuses }) { make() } }

    suspend fun accepts(signed: ByteArray, signature: ByteArray): Boolean {
        // A signature of another size is not one, and it does not reach the cryptography of the platform:
        // for an ECDSA signature of the wrong size one provider throws, and CryptoKit's ends the process.
        if (signature.size != size) return false
        val check = check.get()
        // A provider can throw where another answers false, for bytes that cannot be a signature.
        return refusedAs({ false }) { check(signed, signature) }
    }
}

// What the platform throws when it refuses a key or a signature. In a browser that is a `JsException`, which is no `Exception`:
// so every `Throwable` is caught, but cancellation, and an `Error` such as running out of memory.
private inline fun <A> refusedAs(refused: () -> A, block: () -> A): A = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Error) {
    throw e
} catch (_: Throwable) {
    refused()
}

private val refuses: Check = { _, _ -> false }

// Every byte is compared, however early two differ: how long it takes says nothing about where they differ.
private fun sameBytes(one: ByteArray, other: ByteArray): Boolean {
    if (one.size != other.size) return false
    var difference = 0
    for (index in one.indices) difference = difference or (one[index].toInt() xor other[index].toInt())
    return difference == 0
}

// Apple provider operations borrow the native key pointer. Keep the decoded key in
// the cached closure: retaining only a verifier or generator lets its owner be cleaned up.
private fun <K> K.check(verifier: K.() -> SignatureVerifier): Check =
    { signed, signature -> verifier().tryVerifySignature(signed, signature) }

internal fun interface Sign {
    suspend fun generateSignature(data: ByteArray): ByteArray
}

private fun <K> K.sign(generator: K.() -> SignatureGenerator): Sign =
    Sign { data -> generator().generateSignature(data) }

private suspend fun check(algorithm: Algorithm, key: ByteArray): Check = when (algorithm.family) {
    // The HMAC is made here and compared here: the JDK provider compares with `Arrays.equals`, which stops at the first difference.
    Family.Hmac -> provider.get(HMAC).keyDecoder(algorithm.digest).decodeFromByteArray(HMAC.Key.Format.RAW, key).sign { signatureGenerator() }.let { generator ->
        { signed, signature -> sameBytes(generator.generateSignature(signed), signature) }
    }
    Family.RsaPkcs1 -> provider.get(RSA.PKCS1).publicKeyDecoder(algorithm.digest).decodeFromByteArray(RSA.PublicKey.Format.JWK, key).check { signatureVerifier() }
    Family.RsaPss -> provider.get(RSA.PSS).publicKeyDecoder(algorithm.digest).decodeFromByteArray(RSA.PublicKey.Format.JWK, key).check { signatureVerifier() }
    // A JWS has the signature as R and S after each other, and not as DER.
    Family.Ecdsa -> provider.get(ECDSA).publicKeyDecoder(algorithm.curve).decodeFromByteArray(EC.PublicKey.Format.JWK, key)
        .check { signatureVerifier(algorithm.digest, ECDSA.SignatureFormat.RAW) }
    Family.EdDsa -> provider.get(EdDSA).publicKeyDecoder(EdDSA.Curve.Ed25519).decodeFromByteArray(EdDSA.PublicKey.Format.JWK, key).check { signatureVerifier() }
}

private suspend fun generator(algorithm: Algorithm, key: ByteArray): Sign = when (algorithm.family) {
    Family.Hmac -> provider.get(HMAC).keyDecoder(algorithm.digest).decodeFromByteArray(HMAC.Key.Format.RAW, key).sign { signatureGenerator() }
    Family.RsaPkcs1 -> provider.get(RSA.PKCS1).privateKeyDecoder(algorithm.digest).decodeFromByteArray(RSA.PrivateKey.Format.JWK, key).sign { signatureGenerator() }
    Family.RsaPss -> provider.get(RSA.PSS).privateKeyDecoder(algorithm.digest).decodeFromByteArray(RSA.PrivateKey.Format.JWK, key).sign { signatureGenerator() }
    Family.Ecdsa -> provider.get(ECDSA).privateKeyDecoder(algorithm.curve).decodeFromByteArray(EC.PrivateKey.Format.JWK, key)
        .sign { signatureGenerator(algorithm.digest, ECDSA.SignatureFormat.RAW) }
    Family.EdDsa -> provider.get(EdDSA).privateKeyDecoder(EdDSA.Curve.Ed25519).decodeFromByteArray(EdDSA.PrivateKey.Format.JWK, key).sign { signatureGenerator() }
}

private val Algorithm.isRsa: Boolean get() = family == Family.RsaPkcs1 || family == Family.RsaPss

internal fun requireRsa(algorithm: Algorithm) {
    require(algorithm.isRsa) { "$algorithm is not an algorithm of an RSA key: RS256, RS384, RS512, PS256, PS384 or PS512." }
}

private fun requireSecret(algorithm: Algorithm, secret: ByteArray) {
    require(algorithm.family == Family.Hmac) { "$algorithm is not an HMAC: a secret is the key of HS256, HS384 or HS512." }
    require(secret.size >= algorithm.hashSize) { "A secret for $algorithm has ${algorithm.hashSize} bytes or more, and this one has ${secret.size}." }
}

/**
 * The key that a JWK describes. It raises why this library has no use for one. [private] asks for the key that signs.
 * A key has one algorithm (RFC 8725, 3.1: "each key MUST be used with exactly one algorithm"): its `alg`, or what its kind
 * says. The kind of an RSA key and of a secret says none: without `alg` they have [rsa] and [hmac].
 */
private fun Raise<String>.described(key: JsonObject, rsa: Algorithm, hmac: Algorithm?, private: Boolean): Described {
    if (key.string("use") == "enc") raise("it is a key for encryption")
    (key["key_ops"] as? JsonArray)?.let { operations ->
        val needed = if (private) "sign" else "verify"
        if (operations.none { (it as? JsonPrimitive)?.content == needed }) raise("its key_ops do not have $needed")
    }
    val declared = key.string("alg")?.let { algorithm(it) ?: raise("its algorithm $it is not one for signatures") }
    val kty = key.string("kty")

    // A member that is bytes: base64url without padding. Null when it is not there or is not that.
    fun bytes(member: String): ByteArray? = try {
        key.string(member)?.let(base64::decode)
    } catch (_: IllegalArgumentException) {
        null
    }

    // The algorithms of the key, and the bytes that a signature of it has.
    val [algorithms: Set<Algorithm>, signature: Int] = when (kty) {
        "RSA" -> {
            val modulus = (bytes("n") ?: raise("it has no modulus")).dropWhile { it == 0.toByte() }
            val bits = if (modulus.isEmpty()) 0 else modulus.size * 8 - ((modulus.first().toInt() and 0xFF).countLeadingZeroBits() - 24)
            if (bits < RSA_BITS) raise("it has $bits bits, and an RSA key has $RSA_BITS or more")
            if (bits > RSA_MAX_BITS) raise("it has $bits bits, and an RSA key has $RSA_MAX_BITS or fewer")
            if (bytes("e").let { it == null || it.isEmpty() }) raise("it has no exponent")
            setOfNotNull((declared ?: rsa).takeIf { it.isRsa }) to modulus.size
        }
        "EC" -> {
            val algorithm = (curves[key.string("crv")] ?: raise("its curve ${key.string("crv")} is not P-256, P-384 or P-521")).first
            for (coordinate in ["x", "y"]) {
                val size = bytes(coordinate)?.size ?: raise("it has no $coordinate")
                if (size != algorithm.coordinateSize) raise("its $coordinate has $size bytes, and a coordinate of ${key.string("crv")} has ${algorithm.coordinateSize}")
            }
            setOf(algorithm) to 2 * algorithm.coordinateSize
        }
        "OKP" -> {
            if (key.string("crv") != "Ed25519") raise("its curve ${key.string("crv")} is not Ed25519")
            val size = bytes("x")?.size ?: raise("it has no x")
            if (size != ED25519_SIZE) raise("its x has $size bytes, and a key of Ed25519 has $ED25519_SIZE")
            setOf(Algorithm.EdDSA) to 2 * ED25519_SIZE
        }
        "oct" -> ((declared ?: hmac)?.takeIf { it.family == Family.Hmac } ?: raise("a secret says its algorithm: HS256, HS384 or HS512")).let { setOf(it) to it.hashSize }
        else -> raise("its kty $kty is not RSA, EC, OKP or oct")
    }
    if (algorithms.isEmpty() || (declared != null && declared !in algorithms)) raise("its algorithm $declared is not one of a $kty key")
    if (kty == "oct") {
        val secret = bytes("k") ?: raise("it has no secret")
        if (secret.size < signature) raise("its secret has ${secret.size} bytes, and ${algorithms.single()} needs $signature or more")
        return Described(key.string("kid"), algorithms, signature, secret, null)
    }
    val public = key.only(publicMembers.getValue(kty))
    if (private && privateMembers.getValue(kty).none { it in key }) raise("it is a public key, and a key that signs has its private part")
    val whole = if (private) key.only(publicMembers.getValue(kty) + privateMembers.getValue(kty)) else public
    return Described(key.string("kid"), algorithms, signature, whole.toString().encodeToByteArray(), public)
}

/**
 * [signature] is the bytes of a signature of the key. [material] is the secret of an HMAC, and the JWK of every other key.
 * [public] is what a JWKS document says of the key.
 */
private class Described(val kid: String?, val algorithms: Set<Algorithm>, val signature: Int, val material: ByteArray, val public: JsonObject?) {
    /** The key that verifies. Of a key with a private part it is made from the public part alone. */
    fun key(): Key {
        val material = public?.toString()?.encodeToByteArray() ?: material
        return Key(kid, algorithms.associateWith { algorithm -> Verifying(signature) { check(algorithm, material) } })
    }
}

/**
 * The thumbprint of a public key (RFC 7638, 3): the SHA-256 of its required members alone, in the order of their names and
 * without a space, as base64url. Two texts of one key have one thumbprint, whatever else they say.
 */
internal suspend fun thumbprint(public: JsonObject): String {
    val members = (publicMembers.getValue(public.string("kty")!!) + "kty").sorted()
    val text = members.joinToString(",", "{", "}") { "\"$it\":${JsonPrimitive(public.string(it)!!)}" }
    return base64.encode(provider.get(SHA256).hasher().hash(text.encodeToByteArray()))
}

/**
 * The key that a token carries in its header, `jwk` (RFC 7515, 4.1.3), for the [algorithm] that the token says, and that key
 * as its required members. Null for what is no public key of an asymmetric algorithm: a secret, a key with its private part,
 * a key of another kind than the algorithm.
 */
internal fun carried(jwk: JsonObject, algorithm: Algorithm): Pair<Key, JsonObject>? {
    val kty = jwk.string("kty")
    if (algorithm.family == Family.Hmac || kty !in publicMembers || privateMembers.getValue(kty!!).any { it in jwk }) return null
    val rsa = if (algorithm.isRsa) algorithm else Algorithm.RS256
    val key = recover({ described(jwk, rsa, hmac = null, private = false).key() }) { return null }
    return key to jwk.only(publicMembers.getValue(kty) + "kty")
}

private fun parse(key: String): JsonObject = try {
    parser.parseToJsonElement(key).jsonObject
} catch (e: IllegalArgumentException) {
    throw IllegalArgumentException("A JWK is a JSON object.", e)
}

/**
 * A key that verifies, with the algorithms that it verifies. A token says its algorithm in its header,
 * and it is only believed when its key has that algorithm: a token cannot choose how it is verified.
 * A key alone is also a [KeySource].
 */
class Key internal constructor(val kid: String?, internal val verifiers: Map<Algorithm, Verifying>) : KeySource() {
    val algorithms: Set<Algorithm> get() = verifiers.keys

    internal fun signs(kid: String?): Boolean = kid == null || this.kid == null || this.kid == kid

    context(raise: Raise<JwtProblem>)
    override suspend fun find(kid: String?): KeyCandidates = KeyCandidates(if (signs(kid)) [this] else [])

    override fun toString(): String = "Key(kid=$kid, algorithms=$algorithms)"

    companion object {
        /** A secret that the issuer and this side both know. It has at least the bytes of the hash of [algorithm]. */
        fun secret(algorithm: Algorithm, secret: ByteArray, kid: String? = null): Key {
            requireSecret(algorithm, secret)
            val copy = secret.copyOf()
            return Key(kid, mapOf(algorithm to Verifying(algorithm.hashSize) { check(algorithm, copy) }))
        }

        /**
         * A public key as a JWK (RFC 7517). The curve says the algorithm of an EC key.
         * An RSA key verifies its `alg`, and without one [rsa]: many issuers leave it out. It verifies no second algorithm,
         * since a key is used with one (RFC 8725, 3.1).
         * Throws [IllegalArgumentException] for a key that this library has no use for, and says why.
         */
        fun jwk(key: String, rsa: Algorithm = Algorithm.RS256): Key {
            requireRsa(rsa)
            return recover({ described(parse(key), rsa, hmac = null, private = false).key() }) { throw IllegalArgumentException("This JWK is not a key that verifies: $it.") }
        }

        /** The keys of a JWKS document. A key that this library has no use for is left out, as RFC 7517 asks. */
        fun jwks(document: String, rsa: Algorithm = Algorithm.RS256): List<Key> = jwks(parse(document), rsa)

        internal fun jwks(document: JsonObject, rsa: Algorithm): List<Key> {
            requireRsa(rsa)
            val keys = document["keys"] as? JsonArray ?: throw IllegalArgumentException("A JWKS document has its keys under \"keys\".")
            // A key that this library has no use for is left out: a key set holds keys for other uses too.
            return keys.mapNotNull { key -> (key as? JsonObject)?.let { recover({ described(it, rsa, hmac = null, private = false).key() }) { null } } }
        }
    }
}

/** An incomplete lookup may still have an unnamed key that verifies the signature (RFC 7515, 4.1.4). */
internal class KeyCandidates(val keys: List<Key>, val unavailable: JwtProblem.KeysUnavailable? = null)

/**
 * Where the keys of an issuer come from: a [Key], several with [KeySource], or the document that the issuer publishes with [Jwks].
 * Keys from anywhere else, such as a database, come in as that document: `Jwks { … }`.
 */
sealed class KeySource {
    /** The keys that can have signed a token with this `kid`. A token without one can be signed by any of them, and so can a key without one. */
    context(raise: Raise<JwtProblem>)
    internal abstract suspend fun find(kid: String?): KeyCandidates
}

private class Static(val keys: List<Key>) : KeySource() {
    context(raise: Raise<JwtProblem>)
    override suspend fun find(kid: String?): KeyCandidates = KeyCandidates(keys.filter { it.signs(kid) })
}

fun KeySource(vararg keys: Key): KeySource = Static(keys.toList())

fun KeySource(keys: List<Key>): KeySource = Static(keys.toList())

/**
 * A key that signs, with its one algorithm: for the tokens of our own, and for tests.
 * [verifyingKey] is the key that verifies what it signs, and [jwk] is that key as a JWKS document has it.
 */
class SigningKey internal constructor(
    val algorithm: Algorithm,
    val kid: String?,
    internal val generator: Memo<Sign>,
    val verifyingKey: Key,
    /** The public key as a JWK, with its `kid` and its `alg`. A secret has none: it is not published. */
    val jwk: JsonObject?,
) {
    override fun toString(): String = "SigningKey(kid=$kid, algorithm=$algorithm)"

    /** The public key as its required members alone: what a token that carries its key has in its header (RFC 7515, 4.1.3). */
    internal fun carried(): JsonObject =
        checkNotNull(jwk) { "A secret is not carried by a token: it is not published." }.let { it.only(publicMembers.getValue(it.string("kty")!!) + "kty") }

    /**
     * The thumbprint of the public key (RFC 7638): a name for the key that anyone who sees the key can compute. A token that is
     * bound to a key says this, `cnf.jkt` (RFC 9449, 6.1). A secret has none.
     */
    suspend fun thumbprint(): String = thumbprint(carried())

    companion object {
        /** A secret that the issuer and the verifier both know. It has at least the bytes of the hash of [algorithm]. */
        fun secret(algorithm: Algorithm, secret: ByteArray, kid: String? = null): SigningKey {
            requireSecret(algorithm, secret)
            val copy = secret.copyOf()
            return SigningKey(algorithm, kid, Memo { generator(algorithm, copy) }, Key.secret(algorithm, copy, kid), null)
        }

        /**
         * A private key as a JWK. It signs with [algorithm], or else with its `alg`, or else with what its kind of key
         * says: the curve of an EC key, and RS256 for an RSA key. A secret says one of the first two: `alg` is optional in a
         * JWK (RFC 7517, 4.4), and its kind says none.
         */
        fun jwk(key: String, algorithm: Algorithm? = null): SigningKey {
            val parsed = parse(key)
            val rsa = algorithm?.takeIf { it.isRsa } ?: Algorithm.RS256
            val hmac = algorithm?.takeIf { it.family == Family.Hmac }
            val described = recover({ described(parsed, rsa, hmac, private = true) }) { throw IllegalArgumentException("This JWK is not a key that signs: $it.") }
            require(algorithm == null || algorithm in described.algorithms) {
                "This key does not sign with $algorithm: " + (parsed.string("alg")?.let { "it says $it." } ?: "it is a key of the kind ${parsed.string("kty")}.")
            }
            val signs = algorithm ?: described.algorithms.single()
            if (described.public == null) return secret(signs, described.material, described.kid)
            return of(signs, described.kid, described.public, Memo { generator(signs, described.material) })
        }

        /** A new key. An RSA key has 2048 bits. */
        suspend fun generate(algorithm: Algorithm, kid: String? = null): SigningKey = when (algorithm.family) {
            Family.Hmac -> secret(algorithm, provider.get(HMAC).keyGenerator(algorithm.digest).generateKey().encodeToByteArray(HMAC.Key.Format.RAW), kid)
            Family.RsaPkcs1 -> provider.get(RSA.PKCS1).keyPairGenerator(RSA_BITS.bits, algorithm.digest).generateKey().let { pair ->
                of(algorithm, kid, parse(pair.publicKey.encodeToByteArray(RSA.PublicKey.Format.JWK).decodeToString()), Memo { pair.privateKey.sign { signatureGenerator() } })
            }
            Family.RsaPss -> provider.get(RSA.PSS).keyPairGenerator(RSA_BITS.bits, algorithm.digest).generateKey().let { pair ->
                of(algorithm, kid, parse(pair.publicKey.encodeToByteArray(RSA.PublicKey.Format.JWK).decodeToString()), Memo { pair.privateKey.sign { signatureGenerator() } })
            }
            Family.Ecdsa -> provider.get(ECDSA).keyPairGenerator(algorithm.curve).generateKey().let { pair ->
                val public = parse(pair.publicKey.encodeToByteArray(EC.PublicKey.Format.JWK).decodeToString())
                of(algorithm, kid, public, Memo { pair.privateKey.sign { signatureGenerator(algorithm.digest, ECDSA.SignatureFormat.RAW) } })
            }
            Family.EdDsa -> provider.get(EdDSA).keyPairGenerator(EdDSA.Curve.Ed25519).generateKey().let { pair ->
                of(algorithm, kid, parse(pair.publicKey.encodeToByteArray(EdDSA.PublicKey.Format.JWK).decodeToString()), Memo { pair.privateKey.sign { signatureGenerator() } })
            }
        }

        private fun of(algorithm: Algorithm, kid: String?, public: JsonObject, generator: Memo<Sign>): SigningKey {
            val published = buildJsonObject {
                put("kty", public.string("kty"))
                kid?.let { put("kid", it) }
                put("use", "sig")
                put("alg", algorithm.name)
                for (member in publicMembers.getValue(public.string("kty")!!)) put(member, public.getValue(member))
            }
            // It says its `alg`, so what an RSA key or a secret has without one is not asked.
            val verifying = recover({ described(published, Algorithm.RS256, hmac = null, private = false).key() }) { error("The public part of a key that signs is not a key that verifies: $it.") }
            return SigningKey(algorithm, kid, generator, verifying, published)
        }
    }
}

/** The JWKS document of an issuer with these keys: what it serves at `/.well-known/jwks.json`. A secret is not in it. */
fun jwkSet(vararg keys: SigningKey): JsonObject = buildJsonObject { putJsonArray("keys") { for (key in keys) key.jwk?.let(::add) } }
