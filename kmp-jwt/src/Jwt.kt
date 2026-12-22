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

    /** The algorithm of the token is not one that its key verifies. This is also the answer to `none`. */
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

    /**
     * The keys of the issuer cannot be read, and none are known from before. This says nothing about the token:
     * an API answers it as a service that is not available, and not as a caller that is not let in.
     */
    data class KeysUnavailable(val reason: String) : JwtProblem
}

private class Signed(val header: JsonObject, val payload: ByteArray)

private suspend fun Raise<JwtProblem>.signed(token: String, keys: KeySource): Signed {
    val parts = token.split('.')
    ensure(parts.size == 3) { JwtProblem.Malformed }
    val (header, signature) = try {
        parser.parseToJsonElement(base64.decode(parts[0]).decodeToString()).jsonObject to base64.decode(parts[2])
    } catch (_: IllegalArgumentException) {
        raise(JwtProblem.Malformed)
    }
    val algorithm = algorithm(header.string("alg")) ?: raise(JwtProblem.AlgorithmNotAllowed(header.string("alg") ?: header["alg"]?.toString()))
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
 * A JWT is such a payload with claims: [JwtVerifier] reads those.
 */
context(raise: Raise<JwtProblem>)
suspend fun KeySource.payload(token: String): ByteArray = raise.signed(token, this).payload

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
    private val issuers: Set<String>,
    private val audiences: Set<String>,
    private val type: String?,
    private val leeway: Duration,
    private val requireExpiry: Boolean,
    private val clock: Clock,
) {
    /** The claims of [token], or the reason why it is refused. */
    context(raise: Raise<JwtProblem>)
    suspend fun verify(token: String): C = raise.verified(token)

    private suspend fun Raise<JwtProblem>.verified(token: String): C {
        val signed = signed(token, keys)
        if (type != null) ensure(signed.header.string("typ")?.mediaType() == type.mediaType()) { JwtProblem.WrongType(signed.header.string("typ")) }
        val payload = try {
            parser.parseToJsonElement(signed.payload.decodeToString()).jsonObject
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
        return try {
            parser.decodeFromJsonElement(claims, payload)
        } catch (e: SerializationException) {
            raise(JwtProblem.WrongClaims(e.message.orEmpty()))
        }
    }
}

object Jwt {
    /**
     * A verifier of tokens: `Jwt.verifier<Claims>(keys, issuers = setOf("https://id.example.com"), audiences = setOf("api"))`.
     *
     * A token that has `exp`, `nbf` or `iat` is checked against the [clock], and a clock that is off by [leeway] is not a reason
     * to refuse: one that expired, that is not valid yet, or that was issued in the future is refused.
     * A token without `exp` is refused, as one that never expires, unless [requireExpiry] is false. RFC 7519 makes every claim
     * optional; an access token (RFC 9068, 2.2) and an ID token (OpenID Connect Core, 2) must have `exp`.
     *
     * With [issuers], a token's `iss` is one of them. A token with an `aud` is refused unless one of [audiences] is in it, and so
     * by a verifier without [audiences]: a token of an issuer for one service is not taken by another (RFC 7519, 4.1.3, and
     * RFC 8725, 3.9). [type] is the `typ` that a token must say, such as `at+jwt` for an access token (RFC 9068): a token for
     * one purpose is then not taken for another.
     */
    inline fun <reified C> verifier(
        keys: KeySource,
        issuers: Set<String> = emptySet(),
        audiences: Set<String> = emptySet(),
        type: String? = null,
        leeway: Duration = 30.seconds,
        requireExpiry: Boolean = true,
        clock: Clock = Clock.System,
    ): JwtVerifier<C> = verifier(serializer<C>(), keys, issuers, audiences, type, leeway, requireExpiry, clock)

    fun <C> verifier(
        claims: DeserializationStrategy<C>,
        keys: KeySource,
        issuers: Set<String> = emptySet(),
        audiences: Set<String> = emptySet(),
        type: String? = null,
        leeway: Duration = 30.seconds,
        requireExpiry: Boolean = true,
        clock: Clock = Clock.System,
    ): JwtVerifier<C> = JwtVerifier(claims, keys, issuers, audiences, type, leeway, requireExpiry, clock)

    /** A token of our own: [claims] signed with [key]. The header says the algorithm and the `kid` of the key, and [type]. */
    suspend inline fun <reified C> sign(claims: C, key: SigningKey, type: String = "JWT"): String = sign(serializer<C>(), claims, key, type)

    suspend fun <C> sign(serializer: SerializationStrategy<C>, claims: C, key: SigningKey, type: String = "JWT"): String {
        val header = buildJsonObject {
            put("alg", key.algorithm.name)
            put("typ", type)
            key.kid?.let { put("kid", it) }
        }
        val signed = base64.encode(header.toString().encodeToByteArray()) + "." + base64.encode(parser.encodeToString(serializer, claims).encodeToByteArray())
        return signed + "." + base64.encode(key.generator.get().generateSignature(signed.encodeToByteArray()))
    }
}
