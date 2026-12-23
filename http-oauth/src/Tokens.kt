package http.oauth

import http.Format
import http.MediaType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What a token endpoint answers (RFC 6749, 5.1). [idToken] is what an OpenID provider adds to it (OpenID Connect Core, 3.1.3.3):
 * it is carried here and not verified.
 *
 * Its text shows no token, so it can be logged.
 */
@Serializable
data class Tokens(
    @SerialName("access_token") val accessToken: String,
    @SerialName("token_type") val tokenType: String,
    /** The seconds that [accessToken] lives from when it was answered. An issuer may leave it out. */
    @SerialName("expires_in") val expiresIn: Long? = null,
    @SerialName("refresh_token") val refreshToken: String? = null,
    /** The scopes of [accessToken], with a space between them. An issuer leaves it out when they are those that were asked for (RFC 6749, 3.3). */
    val scope: String? = null,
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

/** The redirect back from the login is not the answer to the login that was started: see [OAuthClient.exchange]. */
data class BadCallback(val reason: String) : OAuthProblem

// A client ignores the members of a response that it does not know (RFC 6749, 5.1), and every issuer adds its own.
internal val oauthJson = Format(MediaType.Application.Json, Json { ignoreUnknownKeys = true })

/** Scopes are words with a space between them (RFC 6749, 3.3). */
internal fun String?.scopes(): Set<String> = this?.split(' ')?.filterTo(LinkedHashSet()) { it.isNotEmpty() } ?: emptySet()
