package http.oauth

import arrow.core.raise.Raise
import http.Authentication
import http.BasicCredentials
import http.HttpHandler
import http.Request
import http.routes
import http.server

/**
 * An issuer for the tests, made of the same [tokenEndpoint] that the client calls. It knows one client, `app`, by [secret],
 * and a public one, `device`. A code is given with [login], which is what the login page of a real one does.
 */
internal class Issuer(private val secret: String = "s3cr:t %") {
    /** What the token endpoint read of each request. */
    val asked = mutableListOf<Pair<BasicCredentials?, TokenRequest>>()

    /** The requests as they came. */
    val seen = mutableListOf<Request>()

    private class Login(val challenge: String, val redirectUri: String, val scopes: Set<String>)

    private val codes = mutableMapOf<String, Login>()
    private var refreshes = 0

    /** The user logged in: the code that the redirect carries back. */
    fun login(challenge: String, redirectUri: String, scopes: Set<String> = emptySet()): String =
        "code-${codes.size + 1}".also { codes[it] = Login(challenge, redirectUri, scopes) }

    private val token = tokenEndpoint().server(Authentication(clientBasic) { it }) { basic, request ->
        asked += basic to request
        val client = client(basic, request)
        when (request.grantType) {
            TokenRequest.CLIENT_CREDENTIALS -> {
                if (client != "app") raise(OAuthError(OAuthError.UNAUTHORIZED_CLIENT))
                if ("root" in request.scopes) raise(OAuthError(OAuthError.INVALID_SCOPE, "root is not for clients"))
                Tokens("access-of-app", "Bearer", 3600, scope = request.scopes.joinToString(" ").ifEmpty { null })
            }
            TokenRequest.AUTHORIZATION_CODE -> {
                // A code is for one use (RFC 6749, 4.1.2).
                val login = codes.remove(request.code) ?: raise(OAuthError(OAuthError.INVALID_GRANT, "the code is not known"))
                if (request.redirectUri != login.redirectUri) raise(OAuthError(OAuthError.INVALID_GRANT, "another redirect_uri"))
                if (request.codeVerifier == null || challenge(request.codeVerifier) != login.challenge) raise(OAuthError(OAuthError.INVALID_GRANT, "the verifier is not the one of the challenge"))
                Tokens("access-of-user", "bearer", 300, "refresh-0", login.scopes.joinToString(" ").ifEmpty { null }, idToken = "id")
            }
            TokenRequest.REFRESH_TOKEN -> {
                if (request.refreshToken != "refresh-$refreshes") raise(OAuthError(OAuthError.INVALID_GRANT, "the refresh token is not known"))
                refreshes++
                Tokens("access-of-user-$refreshes", "Bearer", 300, "refresh-$refreshes")
            }
            else -> raise(OAuthError(OAuthError.UNSUPPORTED_GRANT_TYPE))
        }
    }

    // In `Basic` the id and the secret are form-encoded (RFC 6749, 2.3.1), and in the form the form has decoded them.
    private fun Raise<OAuthError>.client(basic: BasicCredentials?, request: TokenRequest): String = when {
        basic != null -> if (basic.user == "app" && basic.password == formEncoded(secret)) "app" else raise(OAuthError(OAuthError.INVALID_CLIENT))
        request.clientSecret != null -> if (request.clientId == "app" && request.clientSecret == secret) "app" else raise(OAuthError(OAuthError.INVALID_CLIENT))
        request.clientId == "device" -> "device"
        else -> raise(OAuthError(OAuthError.INVALID_CLIENT))
    }

    private val routes = routes(token)

    val handler: HttpHandler = { request -> seen += request; routes(request) }
}
