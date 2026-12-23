package http.oauth

import arrow.core.raise.Raise
import kotlin.concurrent.Volatile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.random.CryptographyRandom
import http.BasicCredentials
import http.GeneratedApi
import http.HttpClient
import http.InRequest
import http.Method
import http.Part
import http.Query
import http.QueryParameters
import http.Rejected
import http.Request
import http.UnexpectedStatus
import http.client
import http.optional
import http.record
import http.target
import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable

/**
 * Who the client is to the issuer, and how it says so at the token endpoint (RFC 6749, 2.3).
 * The text of each shows no secret.
 */
sealed interface ClientAuthentication {
    val id: String

    /**
     * `client_secret_basic`: the id and the secret in `Authorization: Basic`, which every issuer takes (RFC 6749, 2.3.1).
     * Both are form-encoded before they are put together, as the standard asks, so a `:` or a `%` in one of them arrives.
     */
    class Basic(override val id: String, internal val secret: String) : ClientAuthentication {
        override fun toString(): String = "Basic(id=$id)"
    }

    /** `client_secret_post`: the id and the secret in the form, for an issuer that does not read `Authorization` (RFC 6749, 2.3.1). */
    class Post(override val id: String, internal val secret: String) : ClientAuthentication {
        override fun toString(): String = "Post(id=$id)"
    }

    /** A client without a secret: an app on a device, a page in a browser. It says its id in the form (RFC 6749, 2.1 and 4.1.3), and PKCE is what holds its code. */
    class Public(override val id: String) : ClientAuthentication {
        override fun toString(): String = "Public(id=$id)"
    }
}

/**
 * A login that was started (RFC 6749, 4.1.1): the browser of the user is sent to [url], and this is kept until the issuer
 * sends it back to [redirectUri]. Where it is kept is the application's: the session of the user, a cookie that only the
 * server reads. It is serializable for that. [codeVerifier] is a secret of this one login (RFC 7636, 4.1).
 */
@Serializable
data class Authorization(
    val url: String,
    val state: String,
    val codeVerifier: String,
    val redirectUri: String,
    /** The client that started the login, and its issuer: only that client ends it. */
    val clientId: String,
    val issuer: String? = null,
    /** What the ID token of this login says back, when the login asked for `openid` (OpenID Connect Core, 3.1.2.1). */
    val nonce: String? = null,
) {
    // The url has the state in it.
    override fun toString(): String = "Authorization(redirectUri=$redirectUri)"
}

/**
 * What starts a login and ends it with a [T]: an [OAuthClient] ends it with [Tokens], and `OpenIdClient` of `http-oidc` with tokens and
 * the claims of the user. [OAuthLogin] is the two routes of either.
 */
interface LoginClient<out T> {
    context(_: Raise<OAuthProblem>)
    suspend fun authorization(redirectUri: String, scopes: Set<String> = emptySet(), parameters: QueryParameters = QueryParameters.Empty): Authorization

    context(_: Raise<OAuthProblem>)
    suspend fun exchange(authorization: Authorization, callback: Callback): T
}

/**
 * What the issuer sends back in the query of the redirect: a code (RFC 6749, 4.1.2) or an error (4.1.2.1),
 * and who it is when it says so (RFC 9207, 2). Read it with [callback].
 */
data class Callback(
    val code: String? = null,
    val state: String? = null,
    val error: String? = null,
    val errorDescription: String? = null,
    val errorUri: String? = null,
    val issuer: String? = null,
) {
    override fun toString(): String = "Callback(code=${if (code == null) "null" else "***"}, error=$error, errorDescription=$errorDescription, issuer=$issuer)"
}

/** The query of the redirect back from the login, as the input of the endpoint that takes it: `Endpoint(GET, "callback", ok(text())) { callback }`. */
@OptIn(GeneratedApi::class)
val callback: Part<Callback, InRequest> = record(
    "Callback",
    listOf("code", "state", "error", "errorDescription", "errorUri", "issuer"),
    listOf(
        Query.string("code").optional(),
        Query.string("state").optional(),
        Query.string("error").optional(),
        Query.string("error_description").optional(),
        Query.string("error_uri").optional(),
        Query.string("iss").optional(),
    ),
    take = { arrayOf(it.code, it.state, it.error, it.errorDescription, it.errorUri, it.issuer) },
    build = { Callback(it[0] as String?, it[1] as String?, it[2] as String?, it[3] as String?, it[4] as String?, it[5] as String?) },
)

/**
 * A client of an OAuth 2 issuer: it gets access tokens.
 *
 * The simplest one asks the issuer where its endpoints are: `OAuthClient(http, "https://id.example.com", ClientAuthentication.Basic("app", secret))`.
 * Or they are said: [tokenUrl] and [authorizationUrl] are whole URLs, and [http] sends to them whatever origin it has itself.
 * A [tokenUrl] that is a path, `oauth/token`, is one of the origin of [http].
 *
 * - [clientCredentials] is a token for the client itself (RFC 6749, 4.4), and [clientCredentialsTokens] keeps one and renews it.
 * - [authorization] starts the login of a user and [exchange] ends it (RFC 6749, 4.1), always with PKCE (RFC 7636; RFC 9700, 2.1.1).
 * - [refresh] is a new token for a refresh token (RFC 6749, 6), and [userTokens] keeps the tokens of a user and renews them.
 *
 * The implicit and the password grant are not here: they are not to be used (RFC 9700, 2.1.2 and 2.4).
 *
 * [issuer] is the identifier of the issuer, `https://id.example.com`. With it a redirect that names another issuer is refused, and with
 * `issuerInRedirect`, which the metadata of the issuer says, one that names none as well (RFC 9207, 2.4).
 *
 * A refusal is raised as an [OAuthProblem]. A network that fails is the `IOException` of the HTTP client, as for any call.
 *
 * A redirect of the token endpoint or of the metadata is refused, as a [BadResponse]: the client's secret goes to the place that was
 * said. That holds for an [http] that shows redirects, as the JDK's and `fetch` on a server do. OkHttp follows them itself, and sends
 * the form again for a 307: build the client of an issuer with `followRedirects(false)`.
 */
class OAuthClient private constructor(
    known: Endpoints?,
    private val http: HttpClient,
    private val client: ClientAuthentication,
    val issuer: String?,
    private val plainHttp: PlainHttpHosts,
) : LoginClient<Tokens> {
    /** The id that the issuer knows this client by. */
    val clientId: String get() = client.id

    /** What the issuer says of itself, read when it was not yet, or `null` for a client whose endpoints were said. */
    context(_: Raise<OAuthProblem>)
    suspend fun metadata(): IssuerMetadata? = endpoints().metadata

    /** The client of endpoints that are said: no metadata is read. */
    constructor(
        http: HttpClient,
        client: ClientAuthentication,
        tokenUrl: String = "token",
        authorizationUrl: String? = null,
        issuer: String? = null,
        issuerInRedirect: Boolean = false,
        plainHttp: PlainHttpHosts = [],
    ) : this(said(http, client, tokenUrl, authorizationUrl, issuer, issuerInRedirect, plainHttp), http, client, issuer, plainHttp)

    /**
     * The client of [issuer], with the endpoints that its metadata says: see [issuerMetadata]. Nothing is asked here: the metadata
     * is read by the first call that needs it, and once. A read that fails is raised to that call, and the next one reads again,
     * so an application starts while its issuer is away. [discover] reads it now.
     */
    constructor(http: HttpClient, issuer: String, client: ClientAuthentication, plainHttp: PlainHttpHosts = []) :
        this(null, http, client, issuer.also { requireIssuer(it, plainHttp) }, plainHttp)

    @Volatile
    private var known: Endpoints? = known
    private val reading = Mutex()

    context(raise: Raise<OAuthProblem>)
    private suspend fun endpoints(): Endpoints =
        known ?: reading.withLock { known ?: read(http, client, issuerMetadata(http, issuer!!, plainHttp), plainHttp).also { known = it } }

    /**
     * Reads the metadata of the issuer now, when it was not read yet: at the start of an application, to find a wrong setup there
     * and not at the first login. [client] is checked against what the issuer says it takes.
     */
    context(_: Raise<OAuthProblem>)
    suspend fun discover(): OAuthClient = also { endpoints() }

    companion {
        /** The client of [issuer] with its metadata read: `OAuthClient(http, issuer, client).discover()`. */
        context(_: Raise<OAuthProblem>)
        suspend fun discover(http: HttpClient, issuer: String, client: ClientAuthentication, plainHttp: PlainHttpHosts = []): OAuthClient =
            OAuthClient(http, issuer, client, plainHttp).discover()

        /** The client of the issuer that [metadata] is of. */
        context(_: Raise<OAuthProblem>)
        operator fun invoke(http: HttpClient, client: ClientAuthentication, metadata: IssuerMetadata, plainHttp: PlainHttpHosts = []): OAuthClient =
            OAuthClient(read(http, client, metadata, plainHttp), http, client, metadata.issuer, plainHttp)
    }

    /** A token for the client itself, and no user (RFC 6749, 4.4). A [ClientAuthentication.Public] client cannot ask for one: it has nothing to show. */
    context(_: Raise<OAuthProblem>)
    suspend fun clientCredentials(scopes: Set<String> = emptySet()): Tokens {
        require(client !is ClientAuthentication.Public) { "A client without a secret cannot get a token for itself (RFC 6749, 4.4)." }
        return token(TokenRequest(TokenRequest.CLIENT_CREDENTIALS, scopes = scopes))
    }

    /**
     * Starts the login of a user at the authorization endpoint of the issuer (RFC 6749, 4.1.1).
     * The issuer sends the user back to [redirectUri], which is one that the client registered, letter for letter (RFC 9700, 2.1).
     *
     * `state` and the code verifier are new for each login, 256 bits of the platform's random each. The challenge is `S256` (RFC 7636, 4.2).
     * [parameters] are what an issuer or an extension takes besides: `prompt`, `audience`.
     *
     * A login that asks for `openid` has a `nonce`, new as well, which the ID token says back (OpenID Connect Core, 3.1.2.1).
     * This client does not read an ID token: `OpenIdClient` of `http-oidc` does, and compares the two.
     */
    context(_: Raise<OAuthProblem>)
    override suspend fun authorization(redirectUri: String, scopes: Set<String>, parameters: QueryParameters): Authorization {
        val authorizationUrl = checkNotNull(endpoints().authorizationUrl) { "This client was told no authorization endpoint, so it cannot start a login." }
        // A parameter comes once (RFC 6749, 3.1): which of two an issuer would believe, nobody knows.
        val openId = "openid" in scopes
        val twice = (if (openId) RESERVED + "nonce" else RESERVED).filter { it in parameters }
        require(twice.isEmpty()) { "The parameters $twice are written by the login itself." }
        // A scope is a word without a space (RFC 6749, 3.3).
        require(scopes.all { scope -> scope.isNotEmpty() && scope.all { it in '!'..'~' && it != '"' && it != '\\' } }) { "A scope is a word without a space (RFC 6749, 3.3): $scopes." }
        val state = random()
        val verifier = random()
        val nonce = if (openId) random() else null
        var query: QueryParameters = [
            "response_type" to "code",
            "client_id" to client.id,
            "redirect_uri" to redirectUri,
            "state" to state,
            "code_challenge" to challenge(verifier),
            "code_challenge_method" to "S256",
        ]
        if (scopes.isNotEmpty()) query += "scope" to scopes.joinToString(" ")
        if (nonce != null) query += "nonce" to nonce
        // `target` writes `/?a=b`, escaped. A query that the endpoint has already is kept (RFC 6749, 3.1).
        val written = Request(Method.GET, emptyList(), query + parameters).target().substring(2)
        return Authorization(authorizationUrl + (if ('?' in authorizationUrl) '&' else '?') + written, state, verifier, redirectUri, client.id, issuer, nonce)
    }

    /**
     * Ends the login that [authorization] started: [callback] is what the issuer sent back with the user, and its code is changed for tokens (RFC 6749, 4.1.3).
     *
     * A callback with another `state` than the login's is a [BadCallback], whatever else it says: it was not made for this user (RFC 6749, 10.12).
     * So is one that names another issuer than [issuer] (RFC 9207, 2.4). A login that the issuer or the user refused is the [OAuthError] that it says.
     */
    context(raise: Raise<OAuthProblem>)
    override suspend fun exchange(authorization: Authorization, callback: Callback): Tokens {
        if (callback.state != authorization.state) raise.raise(BadCallback("The state is not the one of this login."))
        // A login of another client or another issuer: its code and its verifier are not for this one (RFC 9700, 4.4).
        if (authorization.clientId != client.id || authorization.issuer != issuer) raise.raise(BadCallback("The login was started by another client."))
        // A client that was told no issuer has nothing to compare with, so it believes no redirect that names one (RFC 9207, 2.4).
        if ((callback.issuer ?: issuer.takeUnless { endpoints().issuerInRedirect }) != issuer) {
            raise.raise(BadCallback("The issuer is ${callback.issuer}, and $issuer is expected."))
        }
        if (callback.error != null) raise.raise(OAuthError(callback.error, callback.errorDescription, callback.errorUri))
        val code = callback.code ?: raise.raise(BadCallback("It has no code and no error."))
        return token(
            TokenRequest(TokenRequest.AUTHORIZATION_CODE, code = code, redirectUri = authorization.redirectUri, codeVerifier = authorization.codeVerifier),
        )
    }

    /**
     * New tokens for [refreshToken] (RFC 6749, 6). When the answer has a refresh token, it takes the place of [refreshToken], which may no longer work;
     * when it has none, [refreshToken] stays. [scopes] asks for fewer than the first token had, and empty for the same.
     */
    context(_: Raise<OAuthProblem>)
    suspend fun refresh(refreshToken: String, scopes: Set<String> = emptySet()): Tokens =
        token(TokenRequest(TokenRequest.REFRESH_TOKEN, refreshToken = refreshToken, scopes = scopes))

    context(raise: Raise<OAuthProblem>)
    private suspend fun token(request: TokenRequest): Tokens {
        val authenticated = when (client) {
            is ClientAuthentication.Basic -> request
            is ClientAuthentication.Post -> request.copy(clientId = client.id, clientSecret = client.secret)
            is ClientAuthentication.Public -> request.copy(clientId = client.id)
        }
        val send = endpoints().send
        val answer = try {
            raise.send(authenticated)
        } catch (e: UnexpectedStatus) {
            // A redirect is not followed: it would send the client's secret and the code to a place that the configuration did not name.
            if (e.status.code in 300..399) raise.raise(BadResponse("The token endpoint answered a redirect (${e.status.code}), and a token request is sent to no other place than the one it was given (RFC 6749, 3.2)."))
            raise.raise(BadResponse(e.message ?: "The response has an undeclared status"))
        } catch (_: Rejected) {
            // Not the decoder's message: it quotes the body, which has the tokens.
            raise.raise(BadResponse("The answer of the token endpoint is not the JSON of a token (RFC 6749, 5.1)."))
        }
        // GitHub says a refusal with a 200: an answer that has an `error` is one, whatever its status (RFC 6749, 5.2).
        if (answer.error != null) raise.raise(OAuthError(answer.error, answer.errorDescription, answer.errorUri))
        if (answer.accessToken.isNullOrEmpty()) raise.raise(BadResponse("The answer of the token endpoint has no access_token (RFC 6749, 5.1)."))
        val tokenType = answer.tokenType ?: raise.raise(BadResponse("The answer of the token endpoint has no token_type (RFC 6749, 5.1)."))
        val tokens = Tokens(answer.accessToken, tokenType, answer.expiresIn?.takeIf { it > 0 }, answer.refreshToken, answer.scope, answer.idToken)
        // A token of a type that the client does not know is not used (RFC 6749, 7.1). The type compares without case (5.1).
        if (!tokens.tokenType.equals("Bearer", ignoreCase = true)) raise.raise(BadResponse("The token type is ${tokens.tokenType}, and Bearer is expected."))
        return tokens
    }

    override fun toString(): String = "OAuthClient($client)"
}

/** Where a client sends, and what its issuer does. */
private class Endpoints(
    val send: suspend Raise<OAuthError>.(TokenRequest) -> TokenAnswer,
    val authorizationUrl: String?,
    val issuerInRedirect: Boolean,
    val metadata: IssuerMetadata? = null,
)

private fun sender(http: HttpClient, client: ClientAuthentication, tokenUrl: String): suspend Raise<OAuthError>.(TokenRequest) -> TokenAnswer {
    val basic = (client as? ClientAuthentication.Basic)?.let { BasicCredentials(formEncoded(it.id), formEncoded(it.secret)) }
    return http.at(tokenUrl).let { tokenAnswers(it.path).client(it.http) { basic } }
}

private fun said(http: HttpClient, client: ClientAuthentication, tokenUrl: String, authorizationUrl: String?, issuer: String?, issuerInRedirect: Boolean, plainHttp: PlainHttpHosts): Endpoints {
    if (authorizationUrl != null) unsafe(authorizationUrl, plainHttp)?.let { throw IllegalArgumentException("The authorization endpoint $it") }
    // TLS, because the secret of the client and its tokens go there (RFC 6749, 3.2). A path is of the origin of `http`, which the caller chose.
    if ("://" in tokenUrl) unsafe(tokenUrl, plainHttp)?.let { throw IllegalArgumentException("The token endpoint $it") }
    require(!issuerInRedirect || issuer != null) { "issuerInRedirect compares with an issuer, and none is said." }
    return Endpoints(sender(http, client, tokenUrl), authorizationUrl, issuerInRedirect)
}

context(raise: Raise<OAuthProblem>)
private fun read(http: HttpClient, client: ClientAuthentication, metadata: IssuerMetadata, plainHttp: PlainHttpHosts): Endpoints {
    val tokenUrl = metadata.tokenEndpoint ?: raise.raise(BadResponse("The metadata of ${metadata.issuer} has no token_endpoint."))
    // The document is the issuer's word on where a secret is sent, so its URLs are held to what the standard asks (RFC 6749, 3.1 and 3.2).
    if ("://" !in tokenUrl) raise.raise(BadResponse("The token_endpoint of ${metadata.issuer} is no whole URL: `$tokenUrl`."))
    unsafe(tokenUrl, plainHttp)?.let { raise.raise(BadResponse("The token_endpoint of ${metadata.issuer} $it")) }
    metadata.authorizationEndpoint?.let { url -> unsafe(url, plainHttp)?.let { raise.raise(BadResponse("The authorization_endpoint of ${metadata.issuer} $it")) } }
    // A client without a secret is never refused by this list: Google and Microsoft take one and do not list `none`.
    val method = when (client) {
        is ClientAuthentication.Basic -> "client_secret_basic"
        is ClientAuthentication.Post -> "client_secret_post"
        is ClientAuthentication.Public -> null
    }
    if (method != null && method !in metadata.clientAuthentications) {
        raise.raise(BadResponse("${metadata.issuer} takes ${metadata.clientAuthentications} of a client, and not $method."))
    }
    // Without `S256` a login would have no challenge that holds (RFC 7636, 4.2). An issuer that does not say is taken to have it.
    if (metadata.codeChallenges.isNotEmpty() && "S256" !in metadata.codeChallenges) {
        raise.raise(BadResponse("${metadata.issuer} takes the code challenges ${metadata.codeChallenges}, and not S256."))
    }
    return Endpoints(sender(http, client, tokenUrl), metadata.authorizationEndpoint, metadata.issuerInRedirect, metadata)
}

private val RESERVED = listOf("response_type", "client_id", "redirect_uri", "state", "code_challenge", "code_challenge_method", "scope")

private val base64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

// 32 bytes are 43 letters of base64url: the shortest verifier that the standard allows, and the one that it recommends (RFC 7636, 4.1).
private fun random(): String = base64Url.encode(CryptographyRandom.nextBytes(32))

/** `BASE64URL(SHA256(ASCII(verifier)))` (RFC 7636, 4.2). */
internal suspend fun challenge(verifier: String): String =
    base64Url.encode(CryptographyProvider.Default.get(SHA256).hasher().hash(verifier.encodeToByteArray()))

/** `application/x-www-form-urlencoded` in UTF-8 (RFC 6749, appendix B), which is what the id and the secret are in before they are put in `Basic` (2.3.1). */
internal fun formEncoded(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val char = byte.toInt().toChar()
        when {
            char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "*-._" -> append(char)
            char == ' ' -> append('+')
            else -> append('%').append(HEX[(byte.toInt() shr 4) and 0xF]).append(HEX[byte.toInt() and 0xF])
        }
    }
}

private const val HEX = "0123456789ABCDEF"
