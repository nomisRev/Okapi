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
import kotlin.jvm.JvmInline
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
    @SerialName("introspection_endpoint") val introspectionEndpoint: String? = null,
    @SerialName("pushed_authorization_request_endpoint") val pushedAuthorizationEndpoint: String? = null,
    /** The issuer takes no login that was not pushed to it first (RFC 9126, 5). */
    @SerialName("require_pushed_authorization_requests") val pushedRequestsRequired: Boolean = false,
    @SerialName("end_session_endpoint") val endSessionEndpoint: String? = null,
    @SerialName("device_authorization_endpoint") val deviceAuthorizationEndpoint: String? = null,
    @SerialName("scopes_supported") val scopes: Set<String> = emptySet(),
    /** Without it an issuer takes `client_secret_basic` (RFC 8414, 2). */
    @SerialName("token_endpoint_auth_methods_supported") val clientAuthentications: Set<String> = setOf("client_secret_basic"),
    /** How a client says who it is at the introspection and the revocation endpoint, when the issuer lists it (RFC 8414, 2). */
    @SerialName("introspection_endpoint_auth_methods_supported") val introspectionAuthentications: Set<String>? = null,
    @SerialName("revocation_endpoint_auth_methods_supported") val revocationAuthentications: Set<String>? = null,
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
suspend fun issuerMetadata(http: HttpClient, issuer: String, plainHttp: PlainHttpHosts = []): IssuerMetadata {
    requireIssuer(issuer, plainHttp)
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
            // Not followed: the document of an issuer is at the place that its name gives (RFC 8414, 3.1).
            if (e.status.code in 300..399) raise.raise(BadResponse("$place answered a redirect (${e.status.code}), and the metadata of an issuer is read at no other place (RFC 8414, 3.1)."))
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

/**
 * The hosts that an issuer and its endpoints may be on without TLS: `plainHttp = ["keycloak"]`, for the issuer of a developer
 * or of a test that is reached by a name, as in a compose file. This machine, `localhost`, `127.0.0.1` and `[::1]`, is always one.
 *
 * Every other URL is of `https` (RFC 8414, 2; RFC 6749, 3.1 and 3.2), because the secret of the client, the codes and the tokens go there.
 * It is a list of hosts, and no switch, so that it cannot cover the issuer of production: that one is not in it.
 * A host is a name or an address as the URL has it, without a port.
 */
@JvmInline
value class PlainHttpHosts private constructor(private val hosts: Set<String>) {
    operator fun contains(host: String): Boolean = host.lowercase().let { it in LOOPBACK || it in hosts }

    override fun toString(): String = "PlainHttpHosts(${hosts.joinToString()})"

    companion {
        /** For a literal: `plainHttp = ["keycloak", "id.test"]`. */
        operator fun of(vararg hosts: String): PlainHttpHosts {
            require(hosts.all { host -> host.isNotEmpty() && host.none { it in ":/?#@ " } }) { "A host is a name or an address without a scheme, a port or a path: ${hosts.toList()}." }
            return PlainHttpHosts(hosts.mapTo(LinkedHashSet()) { it.lowercase() })
        }
    }
}

private val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]")

/** An issuer is a URL of https without a query or a fragment (RFC 8414, 2). */
internal fun requireIssuer(issuer: String, plainHttp: PlainHttpHosts) {
    require('?' !in issuer) { "An issuer has no query (RFC 8414, 2), and this is `$issuer`." }
    unsafe(issuer, plainHttp)?.let { throw IllegalArgumentException("The issuer $it") }
}

/**
 * Why [url] is no place to send a credential to, or `null` when it is one: a whole URL of https, without a fragment (RFC 6749, 3.1 and 3.2; RFC 8414, 2).
 * `http` is taken of the hosts of [plainHttp] only.
 */
internal fun unsafe(url: String, plainHttp: PlainHttpHosts): String? {
    val lower = url.lowercase()
    // The host of `http://host:port/path`: to the first of what ends it. One in brackets is an address of IPv6, with its colons.
    val plain = lower.startsWith("http://") && lower.substring(7).let { rest ->
        val end = if (rest.startsWith('[')) rest.indexOf(']') + 1 else rest.indexOfFirst { it in ":/?#" }.let { if (it < 0) rest.length else it }
        end > 0 && (end == rest.length || rest[end] in ":/?#") && '@' !in rest.substring(0, end) && rest.substring(0, end) in plainHttp
    }
    return when {
        !lower.startsWith("https://") && !plain -> "is a URL of https, and of http only on this machine or a host of plainHttp, and this is `$url`."
        '#' in url -> "has no fragment, and this is `$url`."
        requestOrNull(Method.GET, url) == null -> "is a URL, and this is `$url`."
        else -> null
    }
}

/** [http] for one URL: the client that sends there, and the path to ask it for. */
/**
 * This client for the one endpoint [url], a whole URL that an issuer's metadata named, such as its `jwks_uri`: every request goes
 * there, to its origin, its path and its query, whatever the request says. [url] is of `https`, or of a host in [plainHttp]:
 * an `IllegalArgumentException` otherwise.
 */
fun HttpClient.at(url: String, plainHttp: PlainHttpHosts): HttpClient {
    require("://" in url) { "An endpoint of an issuer is a whole URL, and this is `$url`." }
    unsafe(url, plainHttp)?.let { throw IllegalArgumentException("The endpoint $it") }
    return at(url).http
}

internal class Place(val http: HttpClient, val path: String)

/**
 * Where [url] is for this client. A whole URL, `https://id.example.com/oauth/token`, is sent to its own origin, whatever origin the client has:
 * an issuer has its endpoints where it likes, and not always on one host. A path, `oauth/token`, is one of the client's own origin.
 */
internal fun HttpClient.at(url: String): Place {
    if ("://" !in url) return Place(this, url.removePrefix("/"))
    val parsed = requireNotNull(requestOrNull(Method.GET, url)?.takeIf { '#' !in url }) { "An endpoint is a URL of http or https without a fragment, and this is `$url`." }
    // A query that the endpoint has is kept (RFC 6749, 3.1 and 3.2), and so is its path as it is written: `/token/` is not `/token`,
    // and a segment with `%2F` is one segment.
    val there: Middleware = { next -> { request -> next(request.copy(path = parsed.path, origin = parsed.origin, query = parsed.query + request.query)) } }
    return Place(with(there), "")
}
