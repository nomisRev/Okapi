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
import http.Secured
import http.jwt.Jwks
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.JwtVerifier
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import io.github.nomisrev.jwt.SigningKey
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import arrow.core.raise.recover
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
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

    /**
     * `private_key_jwt`: no secret is shared with the issuer. The client signs a token of a minute with [key], whose public half the
     * issuer knows, and sends it with each request (RFC 7523, 2.2 and 3; OpenID Connect Core, 9).
     *
     * The token is for [audience]: the URL of the token endpoint when none is said, as OpenID Connect Core asks and most issuers
     * take. Some take their own identifier instead, `https://id.example.com/`, and the draft that follows RFC 7523 asks for that one.
     */
    class PrivateKeyJwt(
        override val id: String,
        internal val key: SigningKey,
        internal val audience: String? = null,
        internal val lifetime: Duration = 1.minutes,
        internal val clock: Clock = Clock.System,
    ) : ClientAuthentication {
        init {
            require(key.jwk != null) { "private_key_jwt signs with a private key, and this one is a secret that the issuer would have to know." }
        }

        override fun toString(): String = "PrivateKeyJwt(id=$id, key=$key)"
    }
}

/**
 * How the tokens that an issuer signs are checked: an ID token, a logout token. [algorithms] are the ones that are taken, and without
 * them the keys of the issuer say; a clock that is off by [leeway] is no reason to refuse. They are those of `Jwt.verifier`.
 */
class IdTokenChecks(val algorithms: Set<Algorithm> = emptySet(), val leeway: Duration = 30.seconds, val clock: Clock = Clock.System)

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
interface LoginClient<T> {
    context(_: Raise<OAuthProblem>)
    suspend fun authorization(redirectUri: String, scopes: Set<String> = emptySet(), parameters: QueryParameters = QueryParameters.Empty): Authorization

    context(_: Raise<OAuthProblem>)
    suspend fun exchange(authorization: Authorization, callback: Callback): T

    /** Who the user of a login that ended with [result] is at the issuer, when the issuer said: plain OAuth 2 does not. See [Sessions.endOf]. */
    fun owner(result: T): SessionOwner? = null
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
 * - [deviceAuthorization] and [deviceTokens] log a user in on a device without a browser (RFC 8628), and [revoke] ends a token (RFC 7009).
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
    private val idTokens: IdTokenChecks,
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
        revocationUrl: String? = null,
        deviceAuthorizationUrl: String? = null,
        /** Where the keys of the issuer are, a whole URL, for a login with `openid`: its ID token is checked with them. */
        jwksUrl: String? = null,
        idTokens: IdTokenChecks = IdTokenChecks(),
        plainHttp: PlainHttpHosts = [],
    ) : this(said(http, client, tokenUrl, authorizationUrl, issuer, issuerInRedirect, revocationUrl, deviceAuthorizationUrl, jwksUrl, idTokens, plainHttp), http, client, issuer, plainHttp, idTokens)

    /**
     * The client of [issuer], with the endpoints that its metadata says: see [issuerMetadata]. Nothing is asked here: the metadata
     * is read by the first call that needs it, and once. A read that fails is raised to that call, and the next one reads again,
     * so an application starts while its issuer is away. [discover] reads it now.
     */
    constructor(http: HttpClient, issuer: String, client: ClientAuthentication, plainHttp: PlainHttpHosts = [], idTokens: IdTokenChecks = IdTokenChecks()) :
        this(null, http, client, issuer.also { requireIssuer(it, plainHttp) }, plainHttp, idTokens)

    @Volatile
    private var known: Endpoints? = known
    private val reading = Mutex()

    context(raise: Raise<OAuthProblem>)
    private suspend fun endpoints(): Endpoints =
        known ?: reading.withLock { known ?: read(http, client, issuerMetadata(http, issuer!!, plainHttp), plainHttp, idTokens).also { known = it } }

    /**
     * Reads the metadata of the issuer now, when it was not read yet: at the start of an application, to find a wrong setup there
     * and not at the first login. [client] is checked against what the issuer says it takes.
     */
    context(_: Raise<OAuthProblem>)
    suspend fun discover(): OAuthClient = also { endpoints() }

    companion {
        /** The client of [issuer] with its metadata read: `OAuthClient(http, issuer, client).discover()`. */
        context(_: Raise<OAuthProblem>)
        suspend fun discover(http: HttpClient, issuer: String, client: ClientAuthentication, plainHttp: PlainHttpHosts = [], idTokens: IdTokenChecks = IdTokenChecks()): OAuthClient =
            OAuthClient(http, issuer, client, plainHttp, idTokens).discover()

        /** The client of the issuer that [metadata] is of. */
        context(_: Raise<OAuthProblem>)
        operator fun invoke(http: HttpClient, client: ClientAuthentication, metadata: IssuerMetadata, plainHttp: PlainHttpHosts = [], idTokens: IdTokenChecks = IdTokenChecks()): OAuthClient =
            OAuthClient(read(http, client, metadata, plainHttp, idTokens), http, client, metadata.issuer, plainHttp, idTokens)
    }

    /** A token for the client itself, and no user (RFC 6749, 4.4). A [ClientAuthentication.Public] client cannot ask for one: it has nothing to show. */
    context(_: Raise<OAuthProblem>)
    suspend fun clientCredentials(scopes: Set<String> = emptySet()): Tokens {
        require(client !is ClientAuthentication.Public) { "A client without a secret cannot get a token for itself (RFC 6749, 4.4)." }
        return token(ClientForm(TokenRequest.CLIENT_CREDENTIALS, scopes = scopes))
    }

    /**
     * Starts the login of a user at the authorization endpoint of the issuer (RFC 6749, 4.1.1).
     * The issuer sends the user back to [redirectUri], which is one that the client registered, letter for letter (RFC 9700, 2.1).
     *
     * `state` and the code verifier are new for each login, 256 bits of the platform's random each. The challenge is `S256` (RFC 7636, 4.2).
     * [parameters] are what an issuer or an extension takes besides: `prompt`, `audience`.
     *
     * A login that asks for `openid` has a `nonce`, new as well, which the ID token says back (OpenID Connect Core, 3.1.2.1), and
     * [exchange] checks that token. So a client that knows no keys of its issuer cannot ask for `openid`: an `IllegalStateException`
     * when the client was told none, as for an endpoint that it was not told, and a [BadResponse] when the metadata of the issuer has none that can be used.
     */
    context(raise: Raise<OAuthProblem>)
    override suspend fun authorization(redirectUri: String, scopes: Set<String>, parameters: QueryParameters): Authorization {
        val authorizationUrl = checkNotNull(endpoints().authorizationUrl) { "This client was told no authorization endpoint, so it cannot start a login." }
        // A parameter comes once (RFC 6749, 3.1): which of two an issuer would believe, nobody knows.
        val openId = "openid" in scopes
        if (openId && endpoints().verifier == null) {
            endpoints().noKeys?.let { raise.raise(BadResponse(it)) }
            error("This client knows no keys of its issuer, so it cannot check the ID token of a login with `openid`: say `jwksUrl`, or the issuer.")
        }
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
            ClientForm(TokenRequest.AUTHORIZATION_CODE, code = code, redirectUri = authorization.redirectUri, codeVerifier = authorization.codeVerifier),
            authorization.nonce,
        )
    }

    /**
     * New tokens for [refreshToken] (RFC 6749, 6). When the answer has a refresh token, it takes the place of [refreshToken], which may no longer work;
     * when it has none, [refreshToken] stays. [scopes] asks for fewer than the first token had, and empty for the same.
     */
    context(_: Raise<OAuthProblem>)
    suspend fun refresh(refreshToken: String, scopes: Set<String> = emptySet()): Tokens =
        token(ClientForm(TokenRequest.REFRESH_TOKEN, refreshToken = refreshToken, scopes = scopes))

    /**
     * Tells the issuer that [token], an access token or a refresh token of this client, is of no use any more (RFC 7009, 2.1): at a
     * logout, so that a token that leaks later opens nothing. A token that the issuer does not know is revoked as well: there is
     * nothing to tell apart (2.2). [hint] says which of the two it is, `refresh_token` or `access_token`, to an issuer that looks faster with it.
     *
     * Revoking a refresh token ends the access tokens that came of it at an issuer that can do so, and not at every one.
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun revoke(token: String, hint: String? = null) {
        val endpoints = endpoints()
        val revoke = checkNotNull(endpoints.revoke) { "This client was told no revocation endpoint, so it cannot revoke a token." }
        asked("revocation endpoint", "an answer to a revocation (RFC 7009, 2.2)") { revoke(authenticated(ClientForm(token = token, tokenTypeHint = hint), endpoints)) }
    }

    /**
     * Starts the login of a user of a device that has no browser or no keyboard: a television, a command line (RFC 8628, 3.1).
     * Show the user [DeviceAuthorization.verificationUri] and [DeviceAuthorization.userCode], and wait with [deviceTokens].
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun deviceAuthorization(scopes: Set<String> = emptySet()): DeviceAuthorization {
        val endpoints = endpoints()
        val device = checkNotNull(endpoints.device) { "This client was told no device authorization endpoint, so it cannot start a login on a device." }
        // A client that does not authenticate says who it is (RFC 8628, 3.1), as `authenticated` writes it.
        val answer = asked("device authorization endpoint", "the JSON of a device authorization (RFC 8628, 3.2)") { device(authenticated(ClientForm(scopes = scopes), endpoints)) }
        val uri = answer.verificationUri ?: answer.verificationUrl ?: raise.raise(BadResponse("The answer of the device authorization endpoint has no verification_uri (RFC 8628, 3.2)."))
        return DeviceAuthorization(answer.deviceCode, answer.userCode, uri, answer.verificationUriComplete, answer.expiresIn, answer.interval.coerceAtLeast(1))
    }

    /**
     * Waits until the user has logged in for [device], and answers the tokens (RFC 8628, 3.4). The issuer is asked every
     * [DeviceAuthorization.interval] seconds, and five seconds less often each time it says `slow_down` (3.5).
     *
     * It ends with the [OAuthError] of the issuer when the user refuses, `access_denied`, or took too long, `expired_token`; and with
     * `expired_token` of its own when [DeviceAuthorization.expiresIn] is over. Cancel the coroutine to stop waiting.
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun deviceTokens(device: DeviceAuthorization): Tokens {
        var interval = device.interval.coerceAtLeast(1)
        var waited = 0L
        while (true) {
            if (waited + interval > device.expiresIn) raise.raise(OAuthError(EXPIRED_TOKEN, "The user did not log in within ${device.expiresIn} seconds."))
            delay(interval.seconds)
            waited += interval
            val pending = recover({ return token(ClientForm(DEVICE_CODE, deviceCode = device.deviceCode)) }) { it }
            when ((pending as? OAuthError)?.error) {
                "authorization_pending" -> Unit
                "slow_down" -> interval += 5
                else -> raise.raise(pending)
            }
        }
    }

    // How the client says who it is, in the form. In `Authorization` it is said where the endpoint is made: `sender`.
    private suspend fun authenticated(form: ClientForm, endpoints: Endpoints): ClientForm = when (client) {
        is ClientAuthentication.Basic -> form
        is ClientAuthentication.Post -> form.copy(clientId = client.id, clientSecret = client.secret)
        is ClientAuthentication.Public -> form.copy(clientId = client.id)
        is ClientAuthentication.PrivateKeyJwt -> form.copy(clientId = client.id, clientAssertionType = JWT_BEARER, clientAssertion = assertion(client, endpoints.audience!!))
    }

    // What is not the answer of the standard is a `BadResponse`, with nothing of the body in it: the body has the tokens.
    context(raise: Raise<OAuthProblem>)
    private suspend inline fun <A> asked(endpoint: String, expected: String, send: suspend Raise<OAuthError>.() -> A): A = try {
        raise.send()
    } catch (e: UnexpectedStatus) {
        // A redirect is not followed: it would send the client's secret and the code to a place that the configuration did not name.
        if (e.status.code in 300..399) raise.raise(BadResponse("The $endpoint answered a redirect (${e.status.code}), and a request to it is sent to no other place than the one it was given (RFC 6749, 3.2)."))
        raise.raise(BadResponse(e.message ?: "The response has an undeclared status"))
    } catch (_: Rejected) {
        raise.raise(BadResponse("The answer of the $endpoint is not $expected."))
    }

    context(raise: Raise<OAuthProblem>)
    private suspend fun token(form: ClientForm, nonce: String? = null): Tokens {
        val endpoints = endpoints()
        val send = endpoints.send
        val answer = asked("token endpoint", "the JSON of a token (RFC 6749, 5.1)") { send(authenticated(form, endpoints)) }
        // GitHub says a refusal with a 200: an answer that has an `error` is one, whatever its status (RFC 6749, 5.2).
        if (answer.error != null) raise.raise(OAuthError(answer.error, answer.errorDescription, answer.errorUri))
        if (answer.accessToken.isNullOrEmpty()) raise.raise(BadResponse("The answer of the token endpoint has no access_token (RFC 6749, 5.1)."))
        val tokenType = answer.tokenType ?: raise.raise(BadResponse("The answer of the token endpoint has no token_type (RFC 6749, 5.1)."))
        val tokens = Tokens(answer.accessToken, tokenType, answer.expiresIn?.takeIf { it > 0 }, answer.refreshToken, answer.scope, answer.idToken)
        // A token of a type that the client does not know is not used (RFC 6749, 7.1). The type compares without case (5.1).
        if (!tokens.tokenType.equals("Bearer", ignoreCase = true)) raise.raise(BadResponse("The token type is ${tokens.tokenType}, and Bearer is expected."))
        return when {
            // A login with `openid` is answered with an ID token (OpenID Connect Core, 3.1.3.3), and fails when that one does not hold.
            nonce != null -> {
                if (tokens.idToken == null) raise.raise(BadResponse("The answer of the token endpoint has no id_token (OpenID Connect Core, 3.1.3.3)."))
                if (endpoints.verifier == null) raise.raise(BadResponse("This client knows no keys of its issuer, and the login has a nonce to check."))
                tokens.also { idTokenClaims(tokens.idToken, nonce) }
            }
            tokens.idToken == null -> tokens
            // An ID token is checked before it is given, and one that cannot be checked is not given.
            endpoints.verifier == null -> tokens.copy(idToken = null)
            // The issuer has spent the refresh token or the device code by now: the tokens that it answered are given, or they are lost
            // (RFC 6749, 6). Only the ID token that does not hold, or whose keys cannot be read now, is left out.
            else -> recover<OAuthProblem, Tokens>({ tokens.also { idTokenClaims(tokens.idToken, null) } }) { tokens.copy(idToken = null) }
        }
    }

    /**
     * What [token] says, when the issuer signed it for this client and it has not expired: an ID token, a logout token.
     * A key of the issuer's `jwks_uri` signed it, its `iss` is [issuer], this client is in its `aud`, and it has an `exp` that is
     * not over. It is a [BadIdToken] otherwise, and keys that cannot be read are a [BadResponse]: they say nothing of the token.
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun signedClaims(token: String): JsonObject {
        val verifier = endpoints().verifier ?: raise.raise(BadResponse("This client knows no keys of its issuer."))
        return recover({ verifier.verify(token) }) { problem ->
            when (problem) {
                is JwtProblem.KeysUnavailable -> raise.raise(BadResponse("The keys of the issuer cannot be read: ${problem.reason}"))
                else -> raise.raise(BadIdToken(said(problem)))
            }
        }
    }

    /**
     * The claims of [idToken], checked (OpenID Connect Core, 3.1.3.7): [signedClaims], and it has a `sub`, it says when it was
     * issued, an `azp` that it has is this client, and its `nonce` is [nonce], the one of the login that it answers.
     * An ID token that came with a refresh has no nonce to compare (12.2), and is read with `nonce = null`.
     *
     * `at_hash` is not compared: with the code flow the access token came in the same answer, from the token endpoint over TLS (3.1.3.8).
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun idTokenClaims(idToken: String, nonce: String?): JsonObject {
        val payload = signedClaims(idToken)
        // The issuer signs other tokens for this client with the same keys, and they are not the login of a user: an access token says
        // its type (RFC 9068, 2.1), a logout token has `events` (OpenID Connect Back-Channel Logout 1.0, 2.4).
        if (type(idToken).let { it == "at+jwt" || it == "logout+jwt" } || "events" in payload) raise.raise(BadIdToken("It is a token of another type."))
        // `sub` and `iat` are required of an ID token (OpenID Connect Core, 2). `exp`, `iss` and `aud` were required by the verifier.
        if ((payload["sub"] as? JsonPrimitive)?.takeIf { it.isString }?.content.isNullOrEmpty()) raise.raise(BadIdToken("It has no sub."))
        if (payload["iat"].let { it == null || it is JsonNull }) raise.raise(BadIdToken("It does not say when it was issued."))
        // The party that the token was issued to, when it says one, is this client (3.1.3.7, 5).
        payload["azp"]?.let { azp -> if ((azp as? JsonPrimitive)?.content != client.id) raise.raise(BadIdToken("It was issued to another client.")) }
        // The nonce binds the token to the login of this browser: a token of another login is not taken (3.1.3.7, 11).
        if (nonce != null && (payload["nonce"] as? JsonPrimitive)?.takeIf { it.isString }?.content != nonce) raise.raise(BadIdToken("The nonce is not the one of this login."))
        return payload
    }

    override fun toString(): String = "OAuthClient($client)"
}

// The `typ` of a token whose signature was checked, without `application/` and in small letters (RFC 7515, 4.1.9).
private fun type(token: String): String? = try {
    (Json.parseToJsonElement(base64Url.decode(token.substringBefore('.')).decodeToString()) as? JsonObject)
        ?.let { it["typ"] as? JsonPrimitive }?.content?.lowercase()?.removePrefix("application/")
} catch (_: IllegalArgumentException) {
    null
}

/** Where a client sends, and what its issuer does. */
private class Endpoints(
    val send: suspend Raise<OAuthError>.(ClientForm) -> TokenAnswer,
    val authorizationUrl: String?,
    val issuerInRedirect: Boolean,
    val metadata: IssuerMetadata? = null,
    /** Whom a `private_key_jwt` is for: what the client said, or the token endpoint. */
    val audience: String? = null,
    val revoke: (suspend Raise<OAuthError>.(ClientForm) -> Unit)? = null,
    val device: (suspend Raise<OAuthError>.(ClientForm) -> DeviceAnswer)? = null,
    /** Reads what the issuer signed for this client, when its keys are known. */
    val verifier: JwtVerifier<JsonObject>? = null,
    /** Why there is no [verifier], when the metadata of the issuer is why. */
    val noKeys: String? = null,
)

// The keys are read by the first token that needs them, and kept as `Jwks` keeps them.
private fun verifier(http: HttpClient, client: ClientAuthentication, issuer: String, jwksUrl: String, checks: IdTokenChecks, plainHttp: PlainHttpHosts): JwtVerifier<JsonObject> =
    Jwt.verifier(
        JsonObject.serializer(), Jwks(http.at(jwksUrl, plainHttp), path = "", clock = checks.clock),
        issuers = setOf(issuer), audiences = setOf(client.id), algorithms = checks.algorithms, leeway = checks.leeway, clock = checks.clock,
    )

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
    is JwtProblem.WrongClaims -> "Its claims are not the expected ones."
    is JwtProblem.KeysUnavailable -> "The keys of the issuer cannot be read."
}

private fun <A> sender(
    http: HttpClient,
    client: ClientAuthentication,
    url: String,
    endpoint: (String) -> Secured<BasicCredentials?, ClientForm, OAuthError, A>,
): suspend Raise<OAuthError>.(ClientForm) -> A {
    val basic = (client as? ClientAuthentication.Basic)?.let { BasicCredentials(formEncoded(it.id), formEncoded(it.secret)) }
    return http.at(url).let { endpoint(it.path).client(it.http) { basic } }
}

private fun audience(client: ClientAuthentication, tokenUrl: String): String? = (client as? ClientAuthentication.PrivateKeyJwt)?.let {
    it.audience ?: tokenUrl.takeIf { url -> "://" in url }
        ?: throw IllegalArgumentException("A private_key_jwt is for the issuer by its name: say the token endpoint as a whole URL, or the audience.")
}

/** The token that a client authenticates with (RFC 7523, 3): of itself, about itself, for the issuer, for a short time and for one use. */
private suspend fun assertion(client: ClientAuthentication.PrivateKeyJwt, audience: String): String {
    val now = client.clock.now().epochSeconds
    val claims = buildJsonObject {
        put("iss", client.id)
        put("sub", client.id)
        put("aud", audience)
        put("jti", random())
        put("iat", now)
        put("exp", now + client.lifetime.inWholeSeconds)
    }
    return Jwt.sign(JsonObject.serializer(), claims, client.key)
}

private const val JWT_BEARER = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer"
private const val DEVICE_CODE = "urn:ietf:params:oauth:grant-type:device_code"
private const val EXPIRED_TOKEN = "expired_token"

private fun said(
    http: HttpClient,
    client: ClientAuthentication,
    tokenUrl: String,
    authorizationUrl: String?,
    issuer: String?,
    issuerInRedirect: Boolean,
    revocationUrl: String?,
    deviceAuthorizationUrl: String?,
    jwksUrl: String?,
    idTokens: IdTokenChecks,
    plainHttp: PlainHttpHosts,
): Endpoints {
    require(jwksUrl == null || issuer != null) { "Keys are those of an issuer, and none is said: an ID token says whose it is." }
    for ([name, url] in ["revocation" to revocationUrl, "device authorization" to deviceAuthorizationUrl]) {
        if (url != null && "://" in url) unsafe(url, plainHttp)?.let { throw IllegalArgumentException("The $name endpoint $it") }
    }
    if (authorizationUrl != null) unsafe(authorizationUrl, plainHttp)?.let { throw IllegalArgumentException("The authorization endpoint $it") }
    // TLS, because the secret of the client and its tokens go there (RFC 6749, 3.2). A path is of the origin of `http`, which the caller chose.
    if ("://" in tokenUrl) unsafe(tokenUrl, plainHttp)?.let { throw IllegalArgumentException("The token endpoint $it") }
    require(!issuerInRedirect || issuer != null) { "issuerInRedirect compares with an issuer, and none is said." }
    return Endpoints(
        sender(http, client, tokenUrl, ::tokenAnswers), authorizationUrl, issuerInRedirect, null, audience(client, tokenUrl),
        revocationUrl?.let { sender(http, client, it, ::revocations) }, deviceAuthorizationUrl?.let { sender(http, client, it, ::deviceAuthorizations) },
        jwksUrl?.let { verifier(http, client, issuer!!, it, idTokens, plainHttp) },
    )
}

context(raise: Raise<OAuthProblem>)
private fun read(http: HttpClient, client: ClientAuthentication, metadata: IssuerMetadata, plainHttp: PlainHttpHosts, idTokens: IdTokenChecks): Endpoints {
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
        is ClientAuthentication.PrivateKeyJwt -> "private_key_jwt"
    }
    if (method != null && method !in metadata.clientAuthentications) {
        raise.raise(BadResponse("${metadata.issuer} takes ${metadata.clientAuthentications} of a client, and not $method."))
    }
    // Without `S256` a login would have no challenge that holds (RFC 7636, 4.2). An issuer that does not say is taken to have it.
    if (metadata.codeChallenges.isNotEmpty() && "S256" !in metadata.codeChallenges) {
        raise.raise(BadResponse("${metadata.issuer} takes the code challenges ${metadata.codeChallenges}, and not S256."))
    }
    // Endpoints that take the secret of the client, or one of its tokens.
    fun <A> other(name: String, url: String?, endpoint: (String) -> Secured<BasicCredentials?, ClientForm, OAuthError, A>) = url?.let {
        if ("://" !in it) raise.raise(BadResponse("The $name of ${metadata.issuer} is no whole URL: `$it`."))
        unsafe(it, plainHttp)?.let { why -> raise.raise(BadResponse("The $name of ${metadata.issuer} $why")) }
        sender(http, client, it, endpoint)
    }
    val noKeys = metadata.jwksUri.let { url ->
        when {
            url == null -> "The metadata of ${metadata.issuer} has no jwks_uri, so the ID token of a login with `openid` cannot be checked."
            "://" !in url -> "The jwks_uri of ${metadata.issuer} is no whole URL: `$url`."
            else -> unsafe(url, plainHttp)?.let { why -> "The jwks_uri of ${metadata.issuer} $why" }
        }
    }
    return Endpoints(
        sender(http, client, tokenUrl, ::tokenAnswers), metadata.authorizationEndpoint, metadata.issuerInRedirect, metadata, audience(client, tokenUrl),
        other("revocation_endpoint", metadata.revocationEndpoint, ::revocations), other("device_authorization_endpoint", metadata.deviceAuthorizationEndpoint, ::deviceAuthorizations),
        // Keys that cannot be used are no reason to refuse a client that asks for no ID token: a login with `openid` is told why.
        if (noKeys == null) verifier(http, client, metadata.issuer, metadata.jwksUri!!, idTokens, plainHttp) else null,
        noKeys,
    )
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
