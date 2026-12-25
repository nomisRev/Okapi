package io.github.nomisrev.jwt

import arrow.core.raise.Raise
import arrow.core.raise.ensure
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Why a token is refused. */
sealed interface JwtProblem {
    /** Not three parts of base64url, or not JSON where JSON is expected. */
    data object Malformed : JwtProblem

    /** The algorithm of the token is not one that its key verifies, or not one that the verifier takes. This is also the answer to `none`. */
    data class AlgorithmNotAllowed(val algorithm: String?) : JwtProblem

    data class UnknownKey(val kid: String?) : JwtProblem

    data object BadSignature : JwtProblem

    data class Expired(val at: Instant) : JwtProblem

    /** The token has no `exp`, and the verifier requires one: see `requireExpiry` of [Jwt.verifier]. */
    data object NoExpiry : JwtProblem

    data class NotYetValid(val from: Instant) : JwtProblem

    /** The token says that it was issued later than now, by more than the leeway: a clock is wrong, or the token is made up. */
    data class IssuedInTheFuture(val at: Instant) : JwtProblem

    data class WrongIssuer(val issuer: String?) : JwtProblem

    data class WrongAudience(val audience: List<String>) : JwtProblem

    /** The `typ` of the header is not the one that the verifier asks for. */
    data class WrongType(val type: String?) : JwtProblem

    /** The signature is right, and the claims are not the ones of the expected class. */
    data class WrongClaims(val reason: String) : JwtProblem

    /** The claims are those of the expected class, and [claim] does not say what the verifier requires: [JwtVerifier.require]. */
    data class ClaimRefused(val claim: String) : JwtProblem

    /**
     * The keys of the issuer cannot be read, and none are known from before. This says nothing about the token:
     * an API answers it as a service that is not available, and not as a caller that is not let in.
     */
    data class KeysUnavailable(val reason: String) : JwtProblem

    /** An encrypted token that its reader's key does not open: [DecryptionKey.decrypt]. Why is not said (RFC 7516, 11.5). */
    data object NotDecrypted : JwtProblem
}

private class Signed(val header: JsonObject, val payload: ByteArray)

/**
 * The text of a header or of a set of claims, which are "a UTF-8-encoded representation of a completely valid JSON object"
 * (RFC 7519, 7.2, steps 4 and 10). Bytes that are not UTF-8 are not a token, and are not read with U+FFFD in their place
 * (RFC 8725, 3.7). A text that is not JSON by its grammar is not one either, whatever a parser makes of it
 * (RFC 7515, 10.12): [isJson].
 */
private fun Raise<JwtProblem>.jsonText(bytes: ByteArray): String {
    val text = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        raise(JwtProblem.Malformed)
    }
    ensure(isJson(text)) { JwtProblem.Malformed }
    return text
}

private suspend fun Raise<JwtProblem>.signed(token: String, keys: KeySource, algorithms: Set<Algorithm>): Signed {
    // A fourth part says that there are too many, and no more are made: a text of periods is not a string for each of them.
    val parts = token.split('.', limit = 4)
    ensure(parts.size == 3) { JwtProblem.Malformed }
    val [header, signature] = try {
        parser.parseToJsonElement(jsonText(base64.decode(parts[0]))).jsonObject to base64.decode(parts[2])
    } catch (_: IllegalArgumentException) {
        raise(JwtProblem.Malformed)
    }
    val algorithm = algorithm(header.string("alg")) ?: raise(JwtProblem.AlgorithmNotAllowed(header.string("alg") ?: header["alg"]?.toString()))
    // The algorithms that the caller names, and no other is used (RFC 8725, 3.1): refused before a key is looked for.
    ensure(algorithms.isEmpty() || algorithm in algorithms) { JwtProblem.AlgorithmNotAllowed(algorithm.name) }
    // An extension that must be understood, and this library understands none (RFC 7515, 4.1.11).
    ensure("crit" !in header) { JwtProblem.Malformed }
    ensure(header["kid"].let { it == null || (it is JsonPrimitive && it.isString) }) { JwtProblem.Malformed }
    val kid = header.string("kid")
    val candidates = keys.find(kid)
    ensure(candidates.isNotEmpty()) { JwtProblem.UnknownKey(kid) }
    val verifiers = candidates.mapNotNull { it.verifiers[algorithm] }
    ensure(verifiers.isNotEmpty()) { JwtProblem.AlgorithmNotAllowed(algorithm.name) }
    val bytes = "${parts[0]}.${parts[1]}".encodeToByteArray()
    ensure(verifiers.any { it.accepts(bytes, signature) }) { JwtProblem.BadSignature }
    val payload = try {
        base64.decode(parts[1])
    } catch (_: IllegalArgumentException) {
        raise(JwtProblem.Malformed)
    }
    return Signed(header, payload)
}

/**
 * The payload of a compact JWS that one of these keys signed, and nothing about what the payload says.
 * A JWT is such a payload with claims: [JwtVerifier] reads those. [algorithms] are as those of [Jwt.verifier].
 */
context(raise: Raise<JwtProblem>)
suspend fun KeySource.payload(token: String, algorithms: Set<Algorithm> = emptySet()): ByteArray = raise.signed(token, this, algorithms).payload

// `application/jwt` and `JWT` are the same type (RFC 7515, 4.1.9).
private fun String.mediaType(): String = lowercase().removePrefix("application/")

/**
 * Reads a token into claims of type [C]: the signature first, and then what the token says about itself.
 *
 * A claim that the class [C] has without a default is a claim that a token must have:
 * `class Claims(val sub: String, val tenant: String)` refuses a token without a tenant.
 */
class JwtVerifier<C> internal constructor(
    private val claims: DeserializationStrategy<C>,
    private val keys: KeySource,
    private val algorithms: Set<Algorithm>,
    private val issuers: Set<String>,
    private val audiences: Set<String>,
    private val type: String?,
    private val leeway: Duration,
    private val requireExpiry: Boolean,
    private val clock: Clock,
    private val required: List<Pair<String, (C) -> Boolean>> = emptyList(),
) {
    /**
     * This verifier, which also refuses a token whose claims [accepts] does not take, with [JwtProblem.ClaimRefused] of [claim]:
     * `verifier.require("tenant") { it.tenant in tenants }`. [claim] is the name of the claim that [accepts] looks at, for whoever
     * reads the problem. That a claim is there needs no rule: a property without a default is a claim that a token must have.
     * Rules are asked in the order that they were given, after everything else about the token holds.
     */
    fun require(claim: String, accepts: (C) -> Boolean): JwtVerifier<C> =
        JwtVerifier(claims, keys, algorithms, issuers, audiences, type, leeway, requireExpiry, clock, required + (claim to accepts))

    /** The claims of [token], or the reason why it is refused. */
    context(raise: Raise<JwtProblem>)
    suspend fun verify(token: String): C = raise.verified(token)

    private suspend fun Raise<JwtProblem>.verified(token: String): C {
        val signed = signed(token, keys, algorithms)
        if (type != null) ensure(signed.header.string("typ")?.mediaType() == type.mediaType()) { JwtProblem.WrongType(signed.header.string("typ")) }
        val payload = try {
            parser.parseToJsonElement(jsonText(signed.payload)).jsonObject
        } catch (_: IllegalArgumentException) {
            raise(JwtProblem.Malformed)
        }

        // A time is a number of seconds, and it can have a fraction (RFC 7519, 2). One that is there and is not a number is not skipped.
        fun time(name: String): Instant? {
            val claim = payload[name]?.takeIf { it !is JsonNull } ?: return null
            val seconds = (claim as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() } ?: raise(JwtProblem.Malformed)
            return Instant.fromEpochMilliseconds((seconds * 1000).toLong())
        }
        val now = clock.now()
        val expires = time("exp")
        if (expires != null) ensure(now < expires + leeway) { JwtProblem.Expired(expires) } else ensure(!requireExpiry) { JwtProblem.NoExpiry }
        time("nbf")?.let { ensure(now >= it - leeway) { JwtProblem.NotYetValid(it) } }
        time("iat")?.let { ensure(it <= now + leeway) { JwtProblem.IssuedInTheFuture(it) } }
        if (issuers.isNotEmpty()) ensure(payload.string("iss") in issuers) { JwtProblem.WrongIssuer(payload.string("iss")) }
        // A token for an audience is refused by a verifier that is not in it, and by one that names no audience:
        // "If the principal processing the claim does not identify itself with a value in the "aud" claim when this claim
        // is present, then the JWT MUST be rejected" (RFC 7519, 4.1.3).
        // A verifier with several audiences is a service known by several names: one of them is enough.
        val aud = payload["aud"]
        if (audiences.isNotEmpty() || (aud != null && aud !is JsonNull)) {
            // One audience is a string, and more than one are an array.
            val of = when (aud) {
                is JsonArray -> aud.mapNotNull { (it as? JsonPrimitive)?.takeIf { one -> one.isString }?.content }
                is JsonPrimitive -> listOfNotNull(aud.takeIf { it.isString }?.content)
                else -> emptyList()
            }
            ensure(of.any { it in audiences }) { JwtProblem.WrongAudience(of) }
        }
        val read = try {
            parser.decodeFromJsonElement(claims, payload)
        } catch (e: SerializationException) {
            raise(JwtProblem.WrongClaims(e.message.orEmpty()))
        }
        for ((claim, accepts) in required) ensure(accepts(read)) { JwtProblem.ClaimRefused(claim) }
        return read
    }
}

object Jwt {
    /**
     * A verifier of tokens: `Jwt.verifier<Claims>(keys, issuers = setOf("https://id.example.com"), audiences = setOf("api"))`.
     *
     * A token is verified with an algorithm of its key and with no other: the one of its curve, the one that its JWK says, or
     * for an RSA key that says none, `rsa` of the key. [algorithms] are the ones that this verifier takes of those (RFC 8725, 3.1):
     * with `algorithms = setOf(Algorithm.ES256)` a token of another algorithm is refused before a key is looked for.
     * Without [algorithms] it is the keys alone that say.
     *
     * A token that has `exp`, `nbf` or `iat` is checked against the [clock], and a clock that is off by [leeway] is not a reason
     * to refuse: one that expired, that is not valid yet, or that was issued in the future is refused.
     * A token without `exp` is refused, as one that never expires, unless [requireExpiry] is false. RFC 7519 makes every claim
     * optional; an access token (RFC 9068, 2.2) and an ID token (OpenID Connect Core, 2) must have `exp`.
     *
     * With [issuers], a token's `iss` is one of them. Without them no `iss` is checked, where `exp` and `aud` are checked
     * unasked: that the keys are those of the issuer is then for the application to know (RFC 8725, 3.8). A token with an `aud` is refused unless one of [audiences] is in it, and so
     * by a verifier without [audiences]: a token of an issuer for one service is not taken by another (RFC 7519, 4.1.3, and
     * RFC 8725, 3.9). [type] is the `typ` that a token must say, such as `at+jwt` for an access token (RFC 9068): a token for
     * one purpose is then not taken for another.
     */
    inline fun <reified C> verifier(
        keys: KeySource,
        issuers: Set<String> = emptySet(),
        audiences: Set<String> = emptySet(),
        type: String? = null,
        algorithms: Set<Algorithm> = emptySet(),
        leeway: Duration = 30.seconds,
        requireExpiry: Boolean = true,
        clock: Clock = Clock.System,
    ): JwtVerifier<C> = verifier(serializer<C>(), keys, issuers, audiences, type, algorithms, leeway, requireExpiry, clock)

    fun <C> verifier(
        claims: DeserializationStrategy<C>,
        keys: KeySource,
        issuers: Set<String> = emptySet(),
        audiences: Set<String> = emptySet(),
        type: String? = null,
        algorithms: Set<Algorithm> = emptySet(),
        leeway: Duration = 30.seconds,
        requireExpiry: Boolean = true,
        clock: Clock = Clock.System,
    ): JwtVerifier<C> = JwtVerifier(claims, keys, algorithms, issuers, audiences, type, leeway, requireExpiry, clock)

    /**
     * A token of our own: [claims] signed with [key]. The header says the algorithm and the `kid` of the key, and [type].
     * With [carryKey] it also has the public key itself, `jwk` (RFC 7515, 4.1.3): a token that proves that its sender has a key,
     * to a reader that does not know the key. See [selfSigned].
     */
    suspend inline fun <reified C> sign(claims: C, key: SigningKey, type: String = "JWT", carryKey: Boolean = false): String =
        sign(serializer<C>(), claims, key, type, carryKey)

    suspend fun <C> sign(serializer: SerializationStrategy<C>, claims: C, key: SigningKey, type: String = "JWT", carryKey: Boolean = false): String {
        val header = buildJsonObject {
            put("alg", key.algorithm.name)
            put("typ", type)
            key.kid?.let { put("kid", it) }
            if (carryKey) put("jwk", key.carried())
        }
        val signed = base64.encode(header.toString().encodeToByteArray()) + "." + base64.encode(parser.encodeToString(serializer, claims).encodeToByteArray())
        return signed + "." + base64.encode(key.generator.get().generateSignature(signed.encodeToByteArray()))
    }

    /**
     * The claims of a token that carries its own key in its header, `jwk` (RFC 7515, 4.1.3), and the thumbprint of that key.
     *
     * The signature says only that whoever made the token has the key: anyone can make one. What it is worth comes from
     * comparing [SelfSigned.thumbprint] with a thumbprint that is believed for another reason, such as the `cnf.jkt` of an
     * access token (RFC 9449, 6.1). A key that is a secret, or that has its private part, is refused (RFC 9449, 4.3).
     *
     * [type] is the `typ` that the token must say. [algorithms], [leeway] and [clock] are as those of [verifier]; a token
     * without `exp` is taken.
     */
    context(raise: Raise<JwtProblem>)
    suspend fun <C> selfSigned(
        claims: DeserializationStrategy<C>,
        token: String,
        type: String,
        algorithms: Set<Algorithm> = emptySet(),
        leeway: Duration = 30.seconds,
        clock: Clock = Clock.System,
    ): SelfSigned<C> {
        val header = try {
            parser.parseToJsonElement(raise.jsonText(base64.decode(token.substringBefore('.')))).jsonObject
        } catch (_: IllegalArgumentException) {
            raise.raise(JwtProblem.Malformed)
        }
        val algorithm = algorithm(header.string("alg")) ?: raise.raise(JwtProblem.AlgorithmNotAllowed(header.string("alg") ?: header["alg"]?.toString()))
        val [key, public] = (header["jwk"] as? JsonObject)?.let { carried(it, algorithm) } ?: raise.raise(JwtProblem.UnknownKey(header.string("kid")))
        val read = verifier(claims, key, type = type, algorithms = algorithms, leeway = leeway, requireExpiry = false, clock = clock).verify(token)
        return SelfSigned(read, thumbprint(public))
    }

    context(_: Raise<JwtProblem>)
    suspend inline fun <reified C> selfSigned(
        token: String,
        type: String,
        algorithms: Set<Algorithm> = emptySet(),
        leeway: Duration = 30.seconds,
        clock: Clock = Clock.System,
    ): SelfSigned<C> = selfSigned(serializer<C>(), token, type, algorithms, leeway, clock)
}

/** What a token that carries its own key says, and the RFC 7638 thumbprint of that key: [Jwt.selfSigned]. */
class SelfSigned<C>(val claims: C, val thumbprint: String) {
    override fun toString(): String = "SelfSigned(thumbprint=$thumbprint)"
}
