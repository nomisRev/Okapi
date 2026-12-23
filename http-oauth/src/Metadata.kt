package http.oauth

import arrow.core.raise.Raise
import http.Endpoint
import http.HttpClient
import http.Method
import http.Method.GET
import http.Middleware
import http.Rejected
import http.UnexpectedStatus
import http.client
import http.ok
import http.requestOrNull
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What an issuer says of itself (RFC 8414, 2), and an OpenID provider in its configuration (OpenID Connect Discovery, 3):
 * where its endpoints are and what it supports. Only what this library reads is here.
 */
@Serializable
data class IssuerMetadata(
    val issuer: String,
    @SerialName("authorization_endpoint") val authorizationEndpoint: String? = null,
    @SerialName("token_endpoint") val tokenEndpoint: String? = null,
    @SerialName("jwks_uri") val jwksUri: String? = null,
    @SerialName("userinfo_endpoint") val userinfoEndpoint: String? = null,
    @SerialName("revocation_endpoint") val revocationEndpoint: String? = null,
    @SerialName("end_session_endpoint") val endSessionEndpoint: String? = null,
    @SerialName("scopes_supported") val scopes: Set<String> = emptySet(),
    /** Without it an issuer takes `client_secret_basic` (RFC 8414, 2). */
    @SerialName("token_endpoint_auth_methods_supported") val clientAuthentications: Set<String> = setOf("client_secret_basic"),
    @SerialName("code_challenge_methods_supported") val codeChallenges: Set<String> = emptySet(),
    /** The issuer says who it is in the redirect back from a login (RFC 9207, 3). */
    @SerialName("authorization_response_iss_parameter_supported") val issuerInRedirect: Boolean = false,
)

// The largest of the documents of the large issuers has a few kB.
private const val DOCUMENT_LIMIT = 256L * 1024

/**
 * The metadata of [issuer], `https://id.example.com` or `https://example.com/tenant`, read with [http].
 *
 * It is asked where OpenID Connect has it, `<issuer>/.well-known/openid-configuration` (OpenID Connect Discovery, 4.1), and when nothing is
 * there (404) where OAuth 2 has it, `/.well-known/oauth-authorization-server<path of the issuer>` (RFC 8414, 3.1).
 * A document that names another issuer than the one that was asked is refused: it could send the client anywhere (RFC 8414, 3.3).
 */
context(raise: Raise<OAuthProblem>)
suspend fun issuerMetadata(http: HttpClient, issuer: String): IssuerMetadata {
    requireIssuer(issuer)
    val asked = issuer.removeSuffix("/")
    val mark = asked.indexOf('/', asked.indexOf("://") + 3)
    val host = if (mark < 0) asked else asked.substring(0, mark)
    val path = if (mark < 0) "" else asked.substring(mark)
    val places = listOf("$asked/.well-known/openid-configuration", "$host/.well-known/oauth-authorization-server$path")
    for ([index, place] in places.withIndex()) {
        val at = http.at(place)
        val read: suspend () -> IssuerMetadata = Endpoint(GET, at.path, ok(oauthJson<IssuerMetadata>().limit(DOCUMENT_LIMIT))).client(at.http)
        val metadata = try {
            read()
        } catch (e: UnexpectedStatus) {
            if (e.status.code == 404 && index < places.lastIndex) continue
            raise.raise(BadResponse("$place: ${e.message}"))
        } catch (e: Rejected) {
            raise.raise(BadResponse("$place: ${e.message}"))
        }
        // Compared as text: an issuer is an identifier, and nothing normalises it (RFC 8414, 3.3).
        if (metadata.issuer != issuer) {
            raise.raise(BadResponse("$place: the issuer is ${metadata.issuer}, and $issuer was asked"))
        }
        return metadata
    }
    error("unreachable: the last place answers or raises")
}

/** An issuer is a URL of https without a query or a fragment (RFC 8414, 2). */
internal fun requireIssuer(issuer: String) {
    require('?' !in issuer) { "An issuer has no query (RFC 8414, 2), and this is `$issuer`." }
    unsafe(issuer)?.let { throw IllegalArgumentException("The issuer $it") }
}

/**
 * Why [url] is no place to send a credential to, or `null` when it is one: a whole URL of https, without a fragment (RFC 6749, 3.1 and 3.2; RFC 8414, 2).
 * `http` is taken of this machine only, `localhost`, `127.0.0.1` and `[::1]`, which is where a test and a developer have an issuer.
 */
internal fun unsafe(url: String): String? {
    val lower = url.lowercase()
    val loopback = listOf("http://localhost", "http://127.0.0.1", "http://[::1]").any { lower.startsWith(it) && (lower.length == it.length || lower[it.length] in ":/?") }
    return when {
        !lower.startsWith("https://") && !loopback -> "is a URL of https, or of http on this machine, and this is `$url`."
        '#' in url -> "has no fragment, and this is `$url`."
        requestOrNull(Method.GET, url) == null -> "is a URL, and this is `$url`."
        else -> null
    }
}

/** [http] for one URL: the client that sends there, and the path to ask it for. */
internal class Place(val http: HttpClient, val path: String)

/**
 * Where [url] is for this client. A whole URL, `https://id.example.com/oauth/token`, is sent to its own origin, whatever origin the client has:
 * an issuer has its endpoints where it likes, and not always on one host. A path, `oauth/token`, is one of the client's own origin.
 */
internal fun HttpClient.at(url: String): Place {
    if ("://" !in url) return Place(this, url.removePrefix("/"))
    val parsed = requireNotNull(requestOrNull(Method.GET, url)?.takeIf { '#' !in url }) { "An endpoint is a URL of http or https without a fragment, and this is `$url`." }
    // A query that the endpoint has is kept (RFC 6749, 3.1 and 3.2).
    val there: Middleware = { next -> { request -> next(request.copy(origin = parsed.origin, query = parsed.query + request.query)) } }
    return Place(with(there), parsed.path.joinToString("/"))
}
