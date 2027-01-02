package http.oauth

import kotlin.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What an issuer says of a token that is in use (RFC 7662, 2.2): the answer of [OAuthClient.introspect]. Every member but
 * `active` is the issuer's to leave out, so each of them may be missing. [claims] is the whole answer, with what the issuer adds
 * of its own.
 *
 * Its text shows who the token is of and nothing of the token.
 */
class Introspection(val claims: JsonObject) {
    /** The scopes of the token. Empty when the issuer did not say, which is not the same as none. */
    val scopes: Set<String> get() = text("scope").scopes()

    /** The client that the token was given to. */
    val clientId: String? get() = text("client_id")

    /** The user that the token is of, as the issuer knows them: `sub`. A token of a client alone often has none, or the client's id. */
    val subject: String? get() = text("sub")

    /** A name of the user that a person can read. */
    val username: String? get() = text("username")

    /** Who the token is for: `aud`, one name or a list (RFC 7519, 4.1.3). */
    val audiences: Set<String>
        get() = when (val aud = claims["aud"]) {
            is JsonArray -> aud.mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.takeIf { name -> name.isString }?.content }
            is JsonPrimitive -> if (aud.isString) setOf(aud.content) else emptySet()
            else -> emptySet()
        }

    /** The issuer that gave the token. */
    val issuer: String? get() = text("iss")

    /** When the token expires. */
    val expiresAt: Instant? get() = seconds("exp")

    /** Before when the token is not to be used. */
    val notBefore: Instant? get() = seconds("nbf")

    private fun text(name: String): String? = (claims[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    // Seconds since 1970 (RFC 7662, 2.2), which some issuers write with a fraction.
    private fun seconds(name: String): Instant? =
        (claims[name] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { Instant.fromEpochSeconds(it.toLong()) }

    override fun equals(other: Any?): Boolean = other is Introspection && other.claims == claims
    override fun hashCode(): Int = claims.hashCode()
    override fun toString(): String = "Introspection(subject=$subject, clientId=$clientId, scopes=$scopes)"
}
