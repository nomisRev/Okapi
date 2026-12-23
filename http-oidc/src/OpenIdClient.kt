package http.oidc

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.HttpClient
import http.Method
import http.QueryParameters
import http.Request
import http.jwt.Jwks
import http.oauth.Authorization
import http.oauth.BadIdToken
import http.oauth.BadResponse
import http.oauth.Callback
import http.oauth.ClientAuthentication
import http.oauth.LoginClient
import http.oauth.OAuthClient
import http.oauth.OAuthProblem
import http.oauth.PlainHttpHosts
import http.oauth.Tokens
import http.oauth.at
import http.target
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.JwtVerifier
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.serializer
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The tokens of a login with OpenID Connect, and the [claims] of its ID token. There is no other way to them than the check of
 * [OpenIdClient]: claims that are here were signed by the issuer, for this client and for this login.
 */
class OpenIdTokens<out C> internal constructor(val tokens: Tokens, val claims: C) {
    override fun toString(): String = "OpenIdTokens(claims=$claims)"
}

/**
 * The claims that the standard names for a user (OpenID Connect Core, 5.1), of which an issuer gives the ones of the scopes that
 * were asked for: `profile`, `email`. [subject] is who the user is at this issuer, and the only one that is always there (2).
 * A class of one's own has what an issuer adds: `@Serializable class Claims(val sub: String, val groups: List<String> = emptyList())`.
 */
@Serializable
data class StandardClaims(
    @SerialName("sub") val subject: String,
    val name: String? = null,
    @SerialName("given_name") val givenName: String? = null,
    @SerialName("family_name") val familyName: String? = null,
    @SerialName("preferred_username") val preferredUsername: String? = null,
    val email: String? = null,
    /** An `email` that is not verified is what the user typed, and not who the user is. */
    @SerialName("email_verified") val emailVerified: Boolean = false,
    val picture: String? = null,
    val locale: String? = null,
)

/**
 * A client of an OpenID provider: the login of [OAuthClient], and an ID token that is checked before anything of it is read.
 *
 * ```
 * val google = OpenIdClient<StandardClaims>(http, "https://accounts.google.com", ClientAuthentication.Basic(id, secret))
 * val login = OAuthLogin(google, "https://app.example.com/callback", sessions, scopes = ["email"])
 * routes(login.start(), login.callback { signedIn -> User(signedIn.claims.subject, signedIn.claims.email) }, sessions.logout())
 * ```
 *
 * The provider is asked where its endpoints and its keys are (OpenID Connect Discovery, 4), by the first call that needs them, as
 * [OAuthClient] does; [discover] asks now. A login always asks for `openid`, and has a nonce.
 *
 * An ID token is taken when all of this holds (OpenID Connect Core, 3.1.3.7), and is a [BadIdToken] otherwise:
 * - a key of the provider's `jwks_uri` signed it, with an algorithm of that key and one of [algorithms] when there are some;
 * - its `iss` is [issuer], and this client is in its `aud`; an `azp` that it has is this client;
 * - it has not expired, by the [clock] and with [leeway], and it says when it was issued;
 * - it has a `sub`, and its `nonce` is the one of the login.
 *
 * Keys that cannot be read say nothing of the token: that is a [BadResponse]. `at_hash` is not compared: with the code flow the access
 * token came in the same answer as the ID token, from the token endpoint over TLS (3.1.3.8).
 */
class OpenIdClient<C>(
    private val http: HttpClient,
    val issuer: String,
    client: ClientAuthentication,
    private val claims: DeserializationStrategy<C>,
    private val plainHttp: PlainHttpHosts = [],
    private val algorithms: Set<Algorithm> = emptySet(),
    private val leeway: Duration = 30.seconds,
    private val clock: Clock = Clock.System,
) : LoginClient<OpenIdTokens<C>> {
    /** The OAuth 2 client of the same provider: [OAuthClient.refresh], and what else has no ID token in it. */
    val oauth: OAuthClient = OAuthClient(http, issuer, client, plainHttp)

    @Volatile
    private var known: JwtVerifier<JsonObject>? = null
    private val reading = Mutex()

    context(raise: Raise<OAuthProblem>)
    private suspend fun verifier(): JwtVerifier<JsonObject> = known ?: reading.withLock {
        known ?: run {
            val metadata = oauth.metadata()!!
            val jwksUri = metadata.jwksUri ?: raise.raise(BadResponse("The metadata of $issuer has no jwks_uri (OpenID Connect Discovery, 3)."))
            val keys = Jwks(raise.endpoint("jwks_uri", jwksUri), path = "", clock = clock)
            Jwt.verifier(JsonObject.serializer(), keys, issuers = setOf(issuer), audiences = setOf(oauth.clientId), algorithms = algorithms, leeway = leeway, clock = clock)
                .also { known = it }
        }
    }

    // The document is the provider's word on where things are, and its URLs are held to `https` as the token endpoint is.
    private fun Raise<OAuthProblem>.endpoint(name: String, url: String): HttpClient = try {
        http.at(url, plainHttp)
    } catch (e: IllegalArgumentException) {
        raise(BadResponse("The $name of $issuer is refused: ${e.message}"))
    }

    /** Reads the metadata of the provider now, when it was not read yet: at the start of an application, to find a wrong setup there. */
    context(_: Raise<OAuthProblem>)
    suspend fun discover(): OpenIdClient<C> = also { verifier() }

    /** Starts a login as [OAuthClient.authorization] does, with the scope `openid` and so with a nonce (OpenID Connect Core, 3.1.2.1). */
    context(_: Raise<OAuthProblem>)
    override suspend fun authorization(redirectUri: String, scopes: Set<String>, parameters: QueryParameters): Authorization =
        oauth.authorization(redirectUri, setOf("openid") + scopes, parameters)

    /**
     * Ends the login as [OAuthClient.exchange] does, and reads its ID token. An answer without one is a [BadResponse]: a provider
     * gives one for `openid` (OpenID Connect Core, 3.1.3.3).
     */
    context(raise: Raise<OAuthProblem>)
    override suspend fun exchange(authorization: Authorization, callback: Callback): OpenIdTokens<C> {
        // A login that this client did not start has no nonce to compare with, and `exchange` refuses it for its client and its issuer.
        val tokens = oauth.exchange(authorization, callback)
        val nonce = authorization.nonce ?: raise.raise(BadIdToken("The login was started without a nonce."))
        val idToken = tokens.idToken ?: raise.raise(BadResponse("The answer of the token endpoint has no id_token (OpenID Connect Core, 3.1.3.3)."))
        return OpenIdTokens(tokens, claims(idToken, nonce))
    }

    /**
     * The claims of [idToken], checked as the class says. [nonce] is the one of the login that it answers. An ID token that came with
     * a refresh has none to compare (OpenID Connect Core, 12.2), and is read with `nonce = null`: the other checks are the same.
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun claims(idToken: String, nonce: String?): C {
        val verifier = verifier()
        val payload = recover({ verifier.verify(idToken) }) { problem ->
            when (problem) {
                is JwtProblem.KeysUnavailable -> raise.raise(BadResponse("The keys of $issuer cannot be read: ${problem.reason}"))
                else -> raise.raise(BadIdToken(said(problem)))
            }
        }
        // `sub` and `iat` are required of an ID token (OpenID Connect Core, 2). `exp`, `iss` and `aud` were required by the verifier.
        if ((payload["sub"] as? JsonPrimitive)?.takeIf { it.isString }?.content.isNullOrEmpty()) raise.raise(BadIdToken("It has no sub."))
        if (payload["iat"].let { it == null || it is JsonNull }) raise.raise(BadIdToken("It does not say when it was issued."))
        // The party that the token was issued to, when it says one, is this client (3.1.3.7, 5).
        payload["azp"]?.let { azp -> if ((azp as? JsonPrimitive)?.content != oauth.clientId) raise.raise(BadIdToken("It was issued to another client.")) }
        // The nonce binds the token to the login of this browser: a token of another login is not taken (3.1.3.7, 11).
        if (nonce != null && (payload["nonce"] as? JsonPrimitive)?.takeIf { it.isString }?.content != nonce) raise.raise(BadIdToken("The nonce is not the one of this login."))
        return try {
            json.decodeFromJsonElement(claims, payload)
        } catch (e: SerializationException) {
            // Not the decoder's message: it quotes the claim that it could not read.
            raise.raise(BadIdToken("Its claims are not the ones of the class that reads them."))
        }
    }

    /**
     * Where the browser of a user goes to log out at the provider as well (OpenID Connect RP-Initiated Logout 1.0, 2), or `null`
     * for a provider that has no such place. End the session here first: `sessions.end()`.
     *
     * [idToken] is the ID token of the session, by which the provider knows whose session ends without asking. The provider sends the
     * user back to [returnTo], a URL that the client registered for it, with [state] when there is one.
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun logoutUrl(idToken: String? = null, returnTo: String? = null, state: String? = null): String? {
        val url = oauth.metadata()!!.endSessionEndpoint ?: return null
        raise.endpoint("end_session_endpoint", url)
        var query: QueryParameters = ["client_id" to oauth.clientId]
        if (idToken != null) query += "id_token_hint" to idToken
        if (returnTo != null) query += "post_logout_redirect_uri" to returnTo
        if (state != null) query += "state" to state
        return url + (if ('?' in url) '&' else '?') + Request(Method.GET, emptyList(), query).target().substring(2)
    }

    override fun toString(): String = "OpenIdClient($issuer)"
}

/** `OpenIdClient<StandardClaims>(http, "https://id.example.com", ClientAuthentication.Basic(id, secret))`. */
inline fun <reified C> OpenIdClient(
    http: HttpClient,
    issuer: String,
    client: ClientAuthentication,
    plainHttp: PlainHttpHosts = [],
    algorithms: Set<Algorithm> = emptySet(),
    leeway: Duration = 30.seconds,
    clock: Clock = Clock.System,
): OpenIdClient<C> = OpenIdClient(http, issuer, client, serializer<C>(), plainHttp, algorithms, leeway, clock)

// Why a token is refused, without what the token says: its issuer, its audience and its key id are its own words.
private fun said(problem: JwtProblem): String = when (problem) {
    JwtProblem.Malformed -> "It is not a JWT."
    is JwtProblem.AlgorithmNotAllowed -> "Its algorithm is not one that is taken."
    is JwtProblem.UnknownKey -> "No key of the issuer has its key id."
    JwtProblem.BadSignature -> "Its signature is not of a key of the issuer."
    is JwtProblem.Expired -> "It has expired."
    JwtProblem.NoExpiry -> "It does not say when it expires."
    is JwtProblem.NotYetValid -> "It is not valid yet."
    is JwtProblem.IssuedInTheFuture -> "It says that it was issued in the future."
    is JwtProblem.WrongIssuer -> "It is of another issuer."
    is JwtProblem.WrongAudience -> "It is for another client."
    is JwtProblem.WrongType -> "It is a token of another type."
    is JwtProblem.WrongClaims -> "Its claims are not the ones of the class that reads them."
    is JwtProblem.KeysUnavailable -> "The keys of the issuer cannot be read."
}

// An issuer adds claims of its own, and a class names the ones that it reads.
private val json = Json { ignoreUnknownKeys = true }
