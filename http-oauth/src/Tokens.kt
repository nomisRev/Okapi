package http.oauth

import http.Format
import http.MediaType
import kotlinx.serialization.SerialName
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.Json

/**
 * What a token endpoint answers (RFC 6749, 5.1). [idToken] is what an OpenID provider adds to it (OpenID Connect Core, 3.1.3.3).
 * In the tokens that an [OAuthClient] answers it was checked, [OAuthClient.idTokenClaims], or it is not there: a client that has
 * no keys of its issuer answers none.
 *
 * Its text shows no token, so it can be logged.
 */
@Serializable
data class Tokens(
    @SerialName("access_token") val accessToken: String,
    @SerialName("token_type") val tokenType: String,
    /** The seconds that [accessToken] lives from when it was answered. An issuer may leave it out. */
    @SerialName("expires_in") @Serializable(with = LenientSeconds::class) val expiresIn: Long? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    /** The scopes of [accessToken], with a space between them. An issuer leaves it out when they are those that were asked for (RFC 6749, 3.3). */
    @Serializable(with = LenientScope::class) val scope: String? = null,
    @SerialName("id_token") val idToken: String? = null,
) {
    /** [scope] as a set. Empty when the issuer did not say: then they are what was asked for. */
    val scopes: Set<String> get() = scope.scopes()

    override fun toString(): String =
        "Tokens(tokenType=$tokenType, expiresIn=$expiresIn, scope=$scope, refreshToken=${if (refreshToken == null) "null" else "***"}, idToken=${if (idToken == null) "null" else "***"})"
}

/** Why no token was given. */
sealed interface OAuthProblem

/**
 * The issuer refused, and said why: at the token endpoint (RFC 6749, 5.2), or in the redirect back from the login (RFC 6749, 4.1.2.1).
 * [error] is a code of the standard: one of the constants here, or one of an extension.
 */
@Serializable
data class OAuthError(
    val error: String,
    @SerialName("error_description") val description: String? = null,
    @SerialName("error_uri") val uri: String? = null,
) : OAuthProblem {
    companion {
        const val INVALID_REQUEST = "invalid_request"
        const val INVALID_CLIENT = "invalid_client"
        const val INVALID_GRANT = "invalid_grant"
        const val UNAUTHORIZED_CLIENT = "unauthorized_client"
        const val UNSUPPORTED_GRANT_TYPE = "unsupported_grant_type"
        const val INVALID_SCOPE = "invalid_scope"
        const val ACCESS_DENIED = "access_denied"
    }
}

/** The issuer answered, and not with what the standard says: another status, a body that is not the JSON of a token, a token type that is not `Bearer`. */
data class BadResponse(val reason: String) : OAuthProblem

/**
 * The ID token of a login is not one of this issuer for this client and this login (OpenID Connect Core, 3.1.3.7).
 * [reason] has no part of the token.
 */
data class BadIdToken(val reason: String) : OAuthProblem

/** The redirect back from the login is not the answer to the login that was started: see [OAuthClient.exchange]. */
data class BadCallback(val reason: String) : OAuthProblem

// A client ignores the members of a response that it does not know (RFC 6749, 5.1), and every issuer adds its own.
internal val oauthJson = Format(MediaType.Application.Json, Json { ignoreUnknownKeys = true })

/** Scopes are words with a space between them (RFC 6749, 3.3). */
internal fun String?.scopes(): Set<String> = this?.split(' ')?.filterTo(LinkedHashSet()) { it.isNotEmpty() } ?: emptySet()

// What issuers answer besides what the standard says (RFC 6749, 5.1), read as what they mean. Go's `x/oauth2` reads the same.

/** `expires_in` as a number, as a number in a string (PayPal), or with a fraction (`3600.0`). */
internal object LenientSeconds : KSerializer<Long> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("http.oauth.Seconds", PrimitiveKind.LONG)
    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeLong(value)
    override fun deserialize(decoder: Decoder): Long {
        val text = (decoder as JsonDecoder).decodeJsonElement().let { (it as? JsonPrimitive)?.content ?: throw SerializationException("expires_in is no number") }
        return text.toLongOrNull() ?: text.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong() ?: throw SerializationException("expires_in is no number")
    }
}

/** `scope` as a string with spaces, or as a list (Twitch). */
internal object LenientScope : KSerializer<String> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("http.oauth.Scope", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
    override fun deserialize(decoder: Decoder): String = when (val read = (decoder as JsonDecoder).decodeJsonElement()) {
        is JsonArray -> read.joinToString(" ") { (it as? JsonPrimitive)?.content ?: throw SerializationException("scope is no list of strings") }
        is JsonPrimitive -> read.content
        else -> throw SerializationException("scope is no string")
    }
}

/**
 * What a token endpoint answers, before it is known to be tokens: GitHub answers a refusal with a 200, so `error` is looked at first,
 * whatever the status was.
 */
@Serializable
internal class TokenAnswer(
    @SerialName("access_token") val accessToken: String? = null,
    @SerialName("token_type") val tokenType: String? = null,
    @SerialName("expires_in") @Serializable(with = LenientSeconds::class) val expiresIn: Long? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    @Serializable(with = LenientScope::class) val scope: String? = null,
    @SerialName("id_token") val idToken: String? = null,
    val error: String? = null,
    @SerialName("error_description") val errorDescription: String? = null,
    @SerialName("error_uri") val errorUri: String? = null,
)
