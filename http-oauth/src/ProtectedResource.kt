package http.oauth

import arrow.core.raise.Raise
import http.PlainHttpHosts
import http.Endpoint
import http.HttpClient
import http.Method.GET
import http.Rejected
import http.Route
import http.UnexpectedStatus
import http.client
import http.ok
import http.requestOrNull
import http.resourceMetadataUrl
import http.server
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What an API says of itself to a client that knows only its address (RFC 9728, 2): its name, [resource], and the issuers whose
 * tokens it takes. A client reads it where a 401 of the API points, asks [authorizationServers] for a token, and comes back.
 * Only what this library reads or serves is here.
 */
@Serializable
data class ProtectedResource(
    /** The name of the API, a URL of https without a fragment: `https://api.example.com`. A token is asked for it by this name (RFC 8707, 2). */
    val resource: String,
    /** The issuers that give tokens for this API, by their names (RFC 8414, 2). */
    @SerialName("authorization_servers") val authorizationServers: List<String> = emptyList(),
    /** The scopes that a client may ask for to use this API. */
    @SerialName("scopes_supported") val scopes: Set<String> = emptySet(),
    /** How a token is sent: `header`, which is the one way that this library reads (RFC 6750, 2.1). */
    @SerialName("bearer_methods_supported") val bearerMethods: Set<String> = emptySet(),
    /** A name of the API for a person. */
    @SerialName("resource_name") val name: String? = null,
    /** A page for the developer of a client. */
    @SerialName("resource_documentation") val documentation: String? = null,
)

/**
 * The route that serves the metadata of [resource], where its name says: `/.well-known/oauth-protected-resource`, and the path
 * of the name after it (RFC 9728, 3.1). The 401 of an endpoint points there when its security is of the same name:
 * `Security.oauth2(flow).protectedResource(resource.resource)`.
 */
fun protectedResource(resource: ProtectedResource): Route {
    // The path as a request has it, with its escapes undone: `/a%20b` is asked for as the segment `a b`.
    val place = requireNotNull(requestOrNull(GET, resourceMetadataUrl(resource.resource))) { "A protected resource is named by a URL (RFC 9728, 1.2), and this is `${resource.resource}`." }
    // A route is of segments that are not empty and have no `/` in them: `/team//billing`, `/team/billing/` and `/team%2Fbilling` would be served
    // where `/team/billing` is, which is the name of another API. Serve the document of such a name with a handler of your own.
    require(place.path.none { it.isEmpty() || '/' in it }) {
        "The route of the metadata of a resource is at the path of its name, and a path with an empty segment or an escaped `/` has no route here: `${resource.resource}`."
    }
    return Endpoint(GET, place.path.joinToString("/"), ok(oauthJson<ProtectedResource>())).server { resource }
}

// As the metadata of an issuer: a few kB.
private const val DOCUMENT_LIMIT = 256L * 1024

/**
 * The metadata of the API that is named [resource], read with [http] where its name says (RFC 9728, 3.1), or at [at]: the
 * `resource_metadata` of a 401 of the API (5.1).
 *
 * A document that names another resource than the one that was asked is refused (3.3): it could send the client to the
 * issuer of somebody else, with a token request for this API.
 */
context(raise: Raise<OAuthProblem>)
suspend fun protectedResource(http: HttpClient, resource: String, at: String = resourceMetadataUrl(resource), plainHttp: PlainHttpHosts = []): ProtectedResource {
    require('#' !in resource) { "A protected resource has no fragment (RFC 9728, 1.2), and this is `$resource`." }
    unsafe(resource, plainHttp)?.let { throw IllegalArgumentException("The protected resource $it") }
    unsafe(at, plainHttp)?.let { raise.raise(BadResponse("The metadata of $resource $it")) }
    val place = http.at(at)
    val read: suspend () -> ProtectedResource = Endpoint(GET, place.path, ok(oauthJson<ProtectedResource>().limit(DOCUMENT_LIMIT))).client(place.http)
    val metadata = try {
        read()
    } catch (e: UnexpectedStatus) {
        if (e.status.code in 300..399) raise.raise(BadResponse("$at answered a redirect (${e.status.code}), and the metadata of a resource is read at no other place (RFC 9728, 3.1)."))
        raise.raise(BadResponse("$at: ${e.message}"))
    } catch (e: Rejected) {
        raise.raise(BadResponse("$at: ${e.message}"))
    }
    // Compared as text, as the name of an issuer is (RFC 9728, 3.3).
    if (metadata.resource != resource) raise.raise(BadResponse("$at: the resource is ${metadata.resource}, and $resource was asked"))
    return metadata
}
