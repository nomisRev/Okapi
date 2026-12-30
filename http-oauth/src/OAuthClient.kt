package http.oauth

import arrow.core.raise.Raise
import kotlin.concurrent.Volatile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.algorithms.SHA384
import dev.whyoleg.cryptography.algorithms.SHA512
import dev.whyoleg.cryptography.random.CryptographyRandom
import http.PlainHttpHosts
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
import io.github.nomisrev.jwt.DecryptionKey
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.JwtVerifier
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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
import http.Login
import http.StepUp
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

    /**
     * `client_secret_jwt`: the secret is shared with the issuer, and is never sent. The client signs a token of a minute with it,
     * as [PrivateKeyJwt] does with a key (RFC 7523, 2.2 and 3; OpenID Connect Core, 9). [algorithm] is `HS256`, `HS384` or `HS512`,
     * and the secret is at least as long as its hash (RFC 7518, 3.2): 32 bytes for `HS256`.
     */
    class SecretJwt(
        override val id: String,
        secret: String,
        algorithm: Algorithm = Algorithm.HS256,
        internal val audience: String? = null,
        internal val lifetime: Duration = 1.minutes,
        internal val clock: Clock = Clock.System,
    ) : ClientAuthentication {
        internal val key: SigningKey = SigningKey.secret(algorithm, secret.encodeToByteArray())

        override fun toString(): String = "SecretJwt(id=$id)"
    }
}

/**
 * How the tokens that an issuer signs are checked: an ID token, a logout token. [algorithms] are the ones that are taken, and without
 * them the keys of the issuer say; a clock that is off by [leeway] is no reason to refuse. They are those of `Jwt.verifier`.
 *
 * [decryption] is the key of a client that registered one with its issuer, for tokens that the issuer encrypts for it (OpenID
 * Connect Core, 10.2): a token that is encrypted is decrypted with it and then checked as any other, and an ID token that is
 * not encrypted is then refused (3.1.3.7, 1). Its public part, `decryption.jwk`, is what the issuer is given.
 *
 * [trustedAudiences] are who a token of the issuer may be for besides this client: an ID token or a logout token that names any
 * other audience is refused (3.1.3.7, 3). An `azp` that a token has is this client (5), and none is asked of a token for several:
 * the standard asks for it no longer (errata set 2, 3.1.3.7, 4).
 */
class IdTokenChecks(
    val algorithms: Set<Algorithm> = emptySet(),
    val leeway: Duration = 30.seconds,
    val clock: Clock = Clock.System,
    val decryption: DecryptionKey? = null,
    val trustedAudiences: Set<String> = emptySet(),
)

/**
 * Whether a login is sent to the issuer from the client before the user is sent there (RFC 9126), for a client that reads the
 * metadata of its issuer. A client whose endpoints are said pushes when it is told where: `pushedAuthorizationUrl`.
 */
enum class PushedRequests {
    /** A login is pushed to an issuer whose metadata has the endpoint, and written in the URL for every other. */
    WhenOffered,

    /** No login is pushed. An issuer that takes nothing else is a [BadResponse] when its metadata is read. */
    Never,

    /** Every login is pushed. An issuer without the endpoint is a [BadResponse] when its metadata is read. */
    Always,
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
    /** The `max_age` that the login asked for, in seconds: the ID token then says when the user logged in at the issuer, and not longer ago (3.1.2.1). */
    val maxAge: Long? = null,
    /** The APIs that the login asked tokens for, its `resource` parameters: the token request says them again (RFC 8707, 2.2). */
    val resources: List<String> = emptyList(),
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

    /**
     * Starts a login that asks the issuer for what [stepUp] says: one of its classes of authentication, a login no longer ago than
     * its `maxAge`, or both (OpenID Connect Core, 3.1.2.1; RFC 9470, 4). An [InsufficientLogin] from a client that cannot check what
     * comes back: only an ID token says when and how the user logged in, so the login asks for `openid`.
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun authorization(redirectUri: String, scopes: Set<String>, parameters: QueryParameters, stepUp: StepUp): Authorization {
        if ("openid" !in scopes) raise.raise(InsufficientLogin)
        var asked = parameters.without("acr_values").without("max_age")
        if (stepUp.acr.isNotEmpty()) asked += "acr_values" to stepUp.acr.joinToString(" ")
        stepUp.maxAge?.let { asked += "max_age" to it.inWholeSeconds.toString() }
        return authorization(redirectUri, scopes, asked)
    }

    /** How and when the user of a login that ended with [result] logged in at the issuer, when the client read it: `OpenIdClient` does, out of the ID token. */
    fun login(result: T): Login? = null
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
    private val pushed: PushedRequests = PushedRequests.WhenOffered,
    /** The key that the tokens of this client are bound to, and its proofs (RFC 9449). */
    internal val proofs: Proofs? = null,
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
        /** Where the issuer says whether a token is in use: [introspect]. */
        introspectionUrl: String? = null,
        /** Where a login is pushed to before the user is sent to the issuer (RFC 9126): [authorization] does so when this is said. */
        pushedAuthorizationUrl: String? = null,
        /** Where the keys of the issuer are, a whole URL, for a login with `openid`: its ID token is checked with them. */
        jwksUrl: String? = null,
        idTokens: IdTokenChecks = IdTokenChecks(),
        plainHttp: PlainHttpHosts = [],
        dpop: SigningKey? = null,
    ) : this(
        http, client, tokenUrl, authorizationUrl, issuer, issuerInRedirect, revocationUrl, deviceAuthorizationUrl, introspectionUrl,
        pushedAuthorizationUrl, jwksUrl, idTokens, plainHttp,
        dpop?.let {
            // The proof of a request says its URL (RFC 9449, 4.2): a path alone, which the engine completes, cannot be signed.
            require("://" in tokenUrl) { "A client with a key signs the URL of each request to its issuer (RFC 9449, 4.2): say the token endpoint as a whole URL, and not `$tokenUrl`." }
            Proofs(it, idTokens.clock)
        },
        Unit,
    )

    // The proofs are made once, for the endpoints and for the client. `Unit` tells this constructor from the one above.
    private constructor(
        http: HttpClient,
        client: ClientAuthentication,
        tokenUrl: String,
        authorizationUrl: String?,
        issuer: String?,
        issuerInRedirect: Boolean,
        revocationUrl: String?,
        deviceAuthorizationUrl: String?,
        introspectionUrl: String?,
        pushedAuthorizationUrl: String?,
        jwksUrl: String?,
        idTokens: IdTokenChecks,
        plainHttp: PlainHttpHosts,
        proofs: Proofs?,
        @Suppress("UNUSED_PARAMETER") made: Unit,
    ) : this(
        said(http, client, tokenUrl, authorizationUrl, issuer, issuerInRedirect, revocationUrl, deviceAuthorizationUrl, introspectionUrl, pushedAuthorizationUrl, jwksUrl, idTokens, plainHttp, proofs),
        http, client, issuer, plainHttp, idTokens, PushedRequests.WhenOffered, proofs,
    )

    /**
     * The client of [issuer], with the endpoints that its metadata says: see [issuerMetadata]. Nothing is asked here: the metadata
     * is read by the first call that needs it, and once. A read that fails is raised to that call, and the next one reads again,
     * so an application starts while its issuer is away. [discover] reads it now.
     */
    constructor(
        http: HttpClient,
        issuer: String,
        client: ClientAuthentication,
        plainHttp: PlainHttpHosts = [],
        idTokens: IdTokenChecks = IdTokenChecks(),
        pushed: PushedRequests = PushedRequests.WhenOffered,
        dpop: SigningKey? = null,
    ) : this(null, http, client, issuer.also { requireIssuer(it, plainHttp) }, plainHttp, idTokens, pushed, dpop?.let { Proofs(it, idTokens.clock) })

    @Volatile
    private var known: Endpoints? = known
    private val reading = Mutex()

    context(raise: Raise<OAuthProblem>)
    private suspend fun endpoints(): Endpoints =
        known ?: reading.withLock { known ?: read(http, client, issuerMetadata(http, issuer!!, plainHttp), plainHttp, idTokens, pushed, proofs).also { known = it } }

    /**
     * Reads the metadata of the issuer now, when it was not read yet: at the start of an application, to find a wrong setup there
     * and not at the first login. [client] is checked against what the issuer says it takes.
     */
    context(_: Raise<OAuthProblem>)
    suspend fun discover(): OAuthClient = also { endpoints() }

    companion {
        /** The client of [issuer] with its metadata read: `OAuthClient(http, issuer, client).discover()`. */
        context(_: Raise<OAuthProblem>)
        suspend fun discover(
            http: HttpClient,
            issuer: String,
            client: ClientAuthentication,
            plainHttp: PlainHttpHosts = [],
            idTokens: IdTokenChecks = IdTokenChecks(),
            pushed: PushedRequests = PushedRequests.WhenOffered,
            dpop: SigningKey? = null,
        ): OAuthClient = OAuthClient(http, issuer, client, plainHttp, idTokens, pushed, dpop).discover()

        /** The client of the issuer that [metadata] is of. */
        context(_: Raise<OAuthProblem>)
        operator fun invoke(
            http: HttpClient,
            client: ClientAuthentication,
            metadata: IssuerMetadata,
            plainHttp: PlainHttpHosts = [],
            idTokens: IdTokenChecks = IdTokenChecks(),
            pushed: PushedRequests = PushedRequests.WhenOffered,
            dpop: SigningKey? = null,
        ): OAuthClient {
            val proofs = dpop?.let { Proofs(it, idTokens.clock) }
            return OAuthClient(read(http, client, metadata, plainHttp, idTokens, pushed, proofs), http, client, metadata.issuer, plainHttp, idTokens, pushed, proofs)
        }
    }

    /**
     * A token for the client itself, and no user (RFC 6749, 4.4). A [ClientAuthentication.Public] client cannot ask for one: it has nothing to show.
     *
     * [resources] are the APIs that the token is for, each the URL that the API is known by: the issuer then gives a token that
     * only they take, with them as its audience (RFC 8707, 2.2). An issuer that does not know one answers `invalid_target`.
     */
    context(_: Raise<OAuthProblem>)
    suspend fun clientCredentials(scopes: Set<String> = emptySet(), resources: List<String> = emptyList()): Tokens {
        require(client !is ClientAuthentication.Public) { "A client without a secret cannot get a token for itself (RFC 6749, 4.4)." }
        return token(ClientForm(TokenRequest.CLIENT_CREDENTIALS, scopes = scopes, resources = resources.onEach(::resourceIndicator)))
    }

    /**
     * Starts the login of a user at the authorization endpoint of the issuer (RFC 6749, 4.1.1).
     * The issuer sends the user back to [redirectUri], which is one that the client registered, letter for letter (RFC 9700, 2.1).
     *
     * `state` and the code verifier are new for each login, 256 bits of the platform's random each. The challenge is `S256` (RFC 7636, 4.2).
     * [parameters] are what an issuer or an extension takes besides: `prompt`, `audience`.
     *
     * A `resource` among them, or several, names the APIs that the tokens are for (RFC 8707, 2.1): `["resource" to "https://api.example.com"]`.
     * The login keeps them, and [exchange] says them again at the token endpoint, as the issuer expects (2.2).
     *
     * A login that asks for `openid` has a `nonce`, new as well, which the ID token says back (OpenID Connect Core, 3.1.2.1), and
     * [exchange] checks that token. So a client that knows no keys of its issuer cannot ask for `openid`: an `IllegalStateException`
     * when the client was told none, as for an endpoint that it was not told, and a [BadResponse] when the metadata of the issuer has none that can be used.
     *
     * At an issuer that takes pushed requests, the login is sent to it first, from here and with the client saying who it is,
     * and the URL has only the reference that the issuer answered (RFC 9126, 2 and 4): the browser of the user cannot change
     * what is asked, and does not see it. So this call asks the issuer then, and its refusal is raised here. See [PushedRequests].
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
        val maxAge = parameters["max_age"]?.let { requireNotNull(it.toLongOrNull()?.takeIf { age -> age >= 0 }) { "max_age is a number of seconds, and this is `$it`." } }
        require(maxAge == null || openId) { "max_age is of a login with `openid`: the ID token says when the user logged in." }
        val resources = parameters.all("resource").onEach(::resourceIndicator)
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
        // The code of this login is then changed for tokens by who has the key, and by nobody else (RFC 9449, 10).
        if (proofs != null) query += "dpop_jkt" to proofs.thumbprint()
        val push = endpoints().push
        if (push != null) {
            // What is pushed is the request itself, and no reference to another one (RFC 9126, 2.1).
            require("request_uri" !in parameters) { "A login that is pushed has no request_uri of its own (RFC 9126, 2.1)." }
            val expected = "the JSON of a pushed request (RFC 9126, 2.2)"
            val form = authenticated(ClientForm(), endpoints())
            var sent = query + parameters
            // `client_id` is in the request already. A secret or a signed token is how the client says who it is, as at the token endpoint.
            for ([name, value] in ["client_secret" to form.clientSecret, "client_assertion_type" to form.clientAssertionType, "client_assertion" to form.clientAssertion]) {
                if (value != null) sent += name to value
            }
            val answer = asked("pushed authorization request endpoint", expected) { push(sent) }
            if (answer.requestUri.isEmpty()) raise.raise(BadResponse("The answer of the pushed authorization request endpoint is not $expected: it has no request_uri."))
            // The reference is a URI (RFC 9126, 2.2), and it goes into the URL that the browser is sent to.
            if (!absoluteUri(answer.requestUri)) raise.raise(BadResponse("The answer of the pushed authorization request endpoint is not $expected: its request_uri is no URI."))
            query = ["client_id" to client.id, "request_uri" to answer.requestUri]
        } else {
            query += parameters
        }
        // `target` writes `/?a=b`, escaped. A query that the endpoint has already is kept (RFC 6749, 3.1).
        val written = Request(Method.GET, emptyList(), query).target().substring(2)
        return Authorization(authorizationUrl + (if ('?' in authorizationUrl) '&' else '?') + written, state, verifier, redirectUri, client.id, issuer, nonce, maxAge, resources)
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
            ClientForm(
                TokenRequest.AUTHORIZATION_CODE,
                code = code,
                redirectUri = authorization.redirectUri,
                codeVerifier = authorization.codeVerifier,
                resources = authorization.resources,
            ),
            authorization.nonce,
            authorization.maxAge,
        )
    }

    /**
     * New tokens for [refreshToken] (RFC 6749, 6). When the answer has a refresh token, it takes the place of [refreshToken], which may no longer work;
     * when it has none, [refreshToken] stays. [scopes] asks for fewer than the first token had, and empty for the same.
     *
     * An issuer may add a new ID token (OpenID Connect Core, 12.2). One that does not hold, or that cannot be checked now, does not
     * fail the refresh: the issuer has spent [refreshToken] by then, and the tokens that it answered would be lost. They are given
     * without the ID token, and [refused] is told why, once. It is not called when the issuer sent no ID token, which is usual.
     *
     * [resources] asks for an access token for those APIs alone, out of the ones that the login asked for (RFC 8707, 2.2): a login
     * for two APIs gets a token for each this way. Empty asks for what the issuer gives by itself.
     */
    context(_: Raise<OAuthProblem>)
    suspend fun refresh(
        refreshToken: String,
        scopes: Set<String> = emptySet(),
        resources: List<String> = emptyList(),
        refused: (OAuthProblem) -> Unit = {},
    ): Tokens =
        token(ClientForm(TokenRequest.REFRESH_TOKEN, refreshToken = refreshToken, scopes = scopes, resources = resources.onEach(::resourceIndicator)), refused = refused)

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
        taken("revocation endpoint", endpoints.metadata?.revocationAuthentications)
        asked("revocation endpoint", "an answer to a revocation (RFC 7009, 2.2)") { revoke(authenticated(ClientForm(token = token, tokenTypeHint = hint), endpoints)) }
    }

    // An endpoint whose issuer lists how a client says who it is there (RFC 8414, 2), and not the way of this client, is not
    // sent its secret in a way that it does not read. One that lists nothing is asked as the token endpoint is.
    context(raise: Raise<OAuthProblem>)
    private fun taken(endpoint: String, methods: Set<String>?) {
        val method = method(client)
        if (methods != null && method != null && method !in methods) raise.raise(BadResponse("The $endpoint of $issuer takes $methods of a client, and not $method."))
    }

    /**
     * Asks the issuer about [token], for a resource server whose tokens say nothing by themselves (RFC 7662, 2.1): what the issuer
     * says of a token that is in use, and `null` for one that is not, whatever the reason: expired, revoked, never given, or not
     * for the one that asks (2.2). The resource server is a client of the issuer here, and says who it is as [OAuthClient] does.
     *
     * The issuer decides, and what it adds is held to as well: a token that it says has expired, or is not yet to be used, is not
     * in use, and one that it says another issuer gave is a [BadResponse]. With [audience], the name of this resource server, a
     * token that the issuer says is for others is not in use either; one that names nobody is the issuer's to judge (4).
     * [hint] is `access_token` or `refresh_token`, for an issuer that looks faster with it.
     *
     * The issuer is asked at every call, and nothing is kept: a token that was revoked is refused from then on.
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun introspect(token: String, audience: String? = null, hint: String? = null): Introspection? {
        val endpoints = endpoints()
        val introspect = checkNotNull(endpoints.introspect) { "This client was told no introspection endpoint, so it cannot ask about a token." }
        taken("introspection endpoint", endpoints.metadata?.introspectionAuthentications)
        val expected = "the JSON of an introspection (RFC 7662, 2.2)"
        val claims = asked("introspection endpoint", expected) { introspect(authenticated(ClientForm(token = token, tokenTypeHint = hint), endpoints)) }
        // `active` is the one member that is required, and a boolean (RFC 7662, 2.2). What is not `true` lets nobody in.
        val active = (claims["active"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
            ?: raise.raise(BadResponse("The answer of the introspection endpoint is not $expected: it does not say `active`."))
        if (!active) return null
        val said = Introspection(claims)
        if (said.issuer != null && issuer != null && said.issuer != issuer) raise.raise(BadResponse("The token is of ${said.issuer}, and $issuer was asked."))
        val now = idTokens.clock.now()
        if (said.expiresAt?.let { it + idTokens.leeway <= now } == true) return null
        if (said.notBefore?.let { it - idTokens.leeway > now } == true) return null
        // An issuer that says no `aud` at all leaves the question to the resource server (RFC 7662, 2.2). One that says it, also
        // as an empty list or as something that is no name, has answered: the token is not for [audience].
        if (audience != null && claims["aud"] != null && audience !in said.audiences) return null
        return said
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
     *
     * An ID token that does not hold is left out of the tokens, and [refused] is told why, as for [refresh]: the device code is spent.
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun deviceTokens(device: DeviceAuthorization, refused: (OAuthProblem) -> Unit = {}): Tokens {
        var interval = device.interval.coerceAtLeast(1)
        var waited = 0L
        while (true) {
            if (waited + interval > device.expiresIn) raise.raise(OAuthError(EXPIRED_TOKEN, "The user did not log in within ${device.expiresIn} seconds."))
            delay(interval.seconds)
            waited += interval
            val pending = recover({ return token(ClientForm(DEVICE_CODE, deviceCode = device.deviceCode), refused = refused) }) { it }
            when ((pending as? OAuthError)?.error) {
                "authorization_pending" -> Unit
                "slow_down" -> interval += 5
                else -> raise.raise(pending)
            }
        }
    }

    /**
     * [http] for a call that is written by hand with a token of this client: a request that says `Authorization: DPoP <token>`
     * and has its origin is sent with the proof of the client's key about it, and once more with a nonce when it is asked for one
     * (RFC 9449, 7.1 and 9). Every other request goes as it is, and so does every request of a client without a key.
     * An API that is called through [AccessTokens] needs none of this: see `HttpClient.with(security, tokens)`.
     */
    fun proving(http: HttpClient): HttpClient = if (proofs == null) http else http.with({ next ->
        { request ->
            val token = request.headers["Authorization"]?.takeIf { it.startsWith("DPoP ", ignoreCase = true) }?.substring(5)
            val origin = request.origin
            if (token == null || origin == null) next(request) else proofs.send(next, request, origin, token)
        }
    })

    // How the client says who it is, in the form. In `Authorization` it is said where the endpoint is made: `sender`.
    private suspend fun authenticated(form: ClientForm, endpoints: Endpoints): ClientForm = when (client) {
        is ClientAuthentication.Basic -> form
        is ClientAuthentication.Post -> form.copy(clientId = client.id, clientSecret = client.secret)
        is ClientAuthentication.Public -> form.copy(clientId = client.id)
        is ClientAuthentication.PrivateKeyJwt ->
            form.copy(clientId = client.id, clientAssertionType = JWT_BEARER, clientAssertion = assertion(client.id, client.key, client.lifetime, client.clock, endpoints.audience!!))
        is ClientAuthentication.SecretJwt ->
            form.copy(clientId = client.id, clientAssertionType = JWT_BEARER, clientAssertion = assertion(client.id, client.key, client.lifetime, client.clock, endpoints.audience!!))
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
    private suspend fun token(form: ClientForm, nonce: String? = null, maxAge: Long? = null, refused: (OAuthProblem) -> Unit = {}): Tokens {
        val endpoints = endpoints()
        val send = endpoints.send
        taken("token endpoint", endpoints.metadata?.clientAuthentications)
        val answer = asked("token endpoint", "the JSON of a token (RFC 6749, 5.1)") { send(authenticated(form, endpoints)) }
        // GitHub says a refusal with a 200: an answer that has an `error` is one, whatever its status (RFC 6749, 5.2).
        if (answer.error != null) raise.raise(OAuthError(answer.error, answer.errorDescription, answer.errorUri))
        if (answer.accessToken.isNullOrEmpty()) raise.raise(BadResponse("The answer of the token endpoint has no access_token (RFC 6749, 5.1)."))
        val tokenType = answer.tokenType ?: raise.raise(BadResponse("The answer of the token endpoint has no token_type (RFC 6749, 5.1)."))
        // A life of nothing, or of less, is a token that is over, and not one whose life is not known (RFC 6749, 5.1).
        val tokens = Tokens(answer.accessToken, tokenType, answer.expiresIn?.coerceAtLeast(0), answer.refreshToken, answer.scope, answer.idToken)
        // A token of a type that the client does not know is not used (RFC 6749, 7.1). The type compares without case (5.1).
        // A client with a key takes a token that is bound to it, `DPoP` (RFC 9449, 5), and still one that is not.
        val bound = proofs != null && tokens.tokenType.equals("DPoP", ignoreCase = true)
        if (!bound && !tokens.tokenType.equals("Bearer", ignoreCase = true)) {
            raise.raise(BadResponse("The token type is ${tokens.tokenType}, and ${if (proofs == null) "Bearer is" else "Bearer or DPoP are"} expected."))
        }
        return when {
            // A login with `openid` is answered with an ID token (OpenID Connect Core, 3.1.3.3), and fails when that one does not hold.
            nonce != null -> {
                if (tokens.idToken == null) raise.raise(BadResponse("The answer of the token endpoint has no id_token (OpenID Connect Core, 3.1.3.3)."))
                if (endpoints.verifier == null) raise.raise(BadResponse("This client knows no keys of its issuer, and the login has a nonce to check."))
                tokens.also { answered(tokens, nonce, maxAge) }
            }
            tokens.idToken == null -> tokens
            // An ID token is checked before it is given, and one that cannot be checked is not given.
            endpoints.verifier == null -> {
                refused(BadResponse(endpoints.noKeys ?: "This client knows no keys of its issuer."))
                tokens.copy(idToken = null)
            }
            // The issuer has spent the refresh token or the device code by now: the tokens that it answered are given, or they are lost
            // (RFC 6749, 6). Only the ID token that does not hold, or whose keys cannot be read now, is left out.
            else -> recover<OAuthProblem, Tokens>({ tokens.also { answered(tokens, null, null) } }) { problem ->
                refused(problem)
                tokens.copy(idToken = null)
            }
        }
    }

    // The ID token of an answer of the token endpoint: [idTokenClaims], and what ties it to the answer and to the login.
    context(raise: Raise<OAuthProblem>)
    private suspend fun answered(tokens: Tokens, nonce: String?, maxAge: Long?) {
        val idToken = opened(tokens.idToken!!, required = true)
        val payload = checked(idToken, nonce)
        // The hash is not required of the code flow, and compared when it is there (OpenID Connect Core, 3.1.3.8).
        val hash = (payload["at_hash"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (hash != null && hash != accessTokenHash(idToken, tokens.accessToken)) raise.raise(BadIdToken("Its at_hash is not of the access token that came with it."))
        // A login that asked for `max_age` is told when the user logged in, and that is not longer ago (3.1.2.1 and 3.1.3.7, 13).
        if (maxAge != null) {
            val at = (payload["auth_time"] as? JsonPrimitive)?.content?.toLongOrNull() ?: raise.raise(BadIdToken("It does not say when the user logged in, and the login asked with max_age."))
            if (idTokens.clock.now().epochSeconds - at > maxAge + idTokens.leeway.inWholeSeconds) raise.raise(BadIdToken("The user logged in longer ago than the login asked with max_age."))
        }
    }

    /**
     * What [token] says, when the issuer signed it for this client and it has not expired: an ID token, a logout token.
     * A key of the issuer's `jwks_uri` signed it, its `iss` is [issuer], this client is in its `aud`, and it has an `exp` that is
     * not over. It is a [BadIdToken] otherwise, and keys that cannot be read are a [BadResponse]: they say nothing of the token.
     *
     * [expires] is false for what the issuer signs as the answer to a request, which need not say when it expires: a signed
     * UserInfo (OpenID Connect Core, 5.3.2). One that does say is still held to it.
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun signedClaims(token: String, expires: Boolean = true): JsonObject = verified(opened(token, required = false), expires)

    // The signed token inside one that the issuer encrypted for this client (OpenID Connect Core, 10.2), or the token itself.
    // [required] is of an ID token, which a client with a key for it does not take without encryption (3.1.3.7, 1).
    context(raise: Raise<OAuthProblem>)
    private suspend fun opened(token: String, required: Boolean): String {
        val key = idTokens.decryption
        if (token.count { it == '.' } != 4) {
            if (required && key != null) raise.raise(BadIdToken("It is not encrypted, and this client registered a key for its ID tokens."))
            return token
        }
        if (key == null) raise.raise(BadIdToken("It is encrypted, and this client has no key that decrypts it."))
        return recover({ key.decrypt(token) }) { raise.raise(BadIdToken(said(it))) }
    }

    context(raise: Raise<OAuthProblem>)
    private suspend fun verified(token: String, expires: Boolean): JsonObject {
        val verifier = endpoints().verifiers?.let { if (expires) it.expiring else it.lasting } ?: raise.raise(BadResponse("This client knows no keys of its issuer."))
        val payload = recover({ verifier.verify(token) }) { problem ->
            when (problem) {
                is JwtProblem.KeysUnavailable -> raise.raise(BadResponse("The keys of the issuer cannot be read: ${problem.reason}"))
                else -> raise.raise(BadIdToken(said(problem)))
            }
        }
        // The verifier found this client among the audiences. Any other is one that the client was told to trust (OpenID
        // Connect Core, 3.1.3.7, 3), in an ID token and in a logout token alike (Back-Channel Logout 1.0, 2.6, 4).
        val others = when (val audience = payload["aud"]) {
            is JsonArray -> audience.mapNotNull { (it as? JsonPrimitive)?.content }.filter { it != client.id }
            else -> emptyList()
        }
        if (others.any { it !in idTokens.trustedAudiences }) raise.raise(BadIdToken("It is for an audience that this client does not trust."))
        return payload
    }

    /**
     * The claims of [idToken], checked (OpenID Connect Core, 3.1.3.7): [signedClaims], and it has a `sub`, it says when it was
     * issued, it is for no audience besides this client that [IdTokenChecks.trustedAudiences] does not have, an `azp` that it has is this client, and its `nonce` is [nonce], the one of the login that it answers.
     * An ID token that came with a refresh has no nonce to compare (12.2), and is read with `nonce = null`.
     *
     * An ID token of the token endpoint is held to more by [exchange]: its `at_hash`, when it has one, is of the access token of the
     * same answer (3.1.3.8), and after a login with `max_age` its `auth_time` is not longer ago (3.1.3.7, 13).
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun idTokenClaims(idToken: String, nonce: String?): JsonObject = checked(opened(idToken, required = true), nonce)

    // [idTokenClaims] of a token that is not encrypted, or not any more.
    context(raise: Raise<OAuthProblem>)
    private suspend fun checked(idToken: String, nonce: String?): JsonObject {
        val payload = verified(idToken, expires = true)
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

// The header of a token whose signature was checked.
private fun header(token: String): JsonObject? = try {
    Json.parseToJsonElement(base64Url.decode(token.substringBefore('.')).decodeToString()) as? JsonObject
} catch (_: IllegalArgumentException) {
    null
}

// Its `typ`, without `application/` and in small letters (RFC 7515, 4.1.9).
private fun type(token: String): String? = (header(token)?.get("typ") as? JsonPrimitive)?.content?.lowercase()?.removePrefix("application/")

/** Where a client sends, and what its issuer does. */
private class Endpoints(
    val send: suspend Raise<OAuthError>.(ClientForm) -> TokenAnswer,
    val authorizationUrl: String?,
    val issuerInRedirect: Boolean,
    val metadata: IssuerMetadata? = null,
    /** Whom a `private_key_jwt` is for: what the client said, or the token endpoint. */
    val audience: String? = null,
    val revoke: (suspend Raise<OAuthError>.(ClientForm) -> http.Status.Ok)? = null,
    val device: (suspend Raise<OAuthError>.(ClientForm) -> DeviceAnswer)? = null,
    val introspect: (suspend Raise<OAuthError>.(ClientForm) -> JsonObject)? = null,
    /** Takes the request of a login before the user is sent to the issuer (RFC 9126, 2). */
    val push: (suspend Raise<OAuthError>.(QueryParameters) -> PushedAnswer)? = null,
    /** Reads what the issuer signed for this client, when its keys are known. */
    val verifiers: Verifiers? = null,
    /** Why there is no [verifier], when the metadata of the issuer is why. */
    val noKeys: String? = null,
) {
    val verifier: JwtVerifier<JsonObject>? get() = verifiers?.expiring
}

/** Two readers over the same keys: of a token that says when it expires, and of an answer that need not (a signed UserInfo). */
private class Verifiers(val expiring: JwtVerifier<JsonObject>, val lasting: JwtVerifier<JsonObject>)

// The keys are read by the first token that needs them, and kept as `Jwks` keeps them.
private fun verifier(http: HttpClient, client: ClientAuthentication, issuer: String, jwksUrl: String, checks: IdTokenChecks, plainHttp: PlainHttpHosts): Verifiers {
    val keys = Jwks(http.at(jwksUrl, plainHttp), path = "", clock = checks.clock)
    fun reader(expiry: Boolean) = Jwt.verifier(
        JsonObject.serializer(), keys,
        issuers = setOf(issuer), audiences = setOf(client.id), algorithms = checks.algorithms, leeway = checks.leeway, requireExpiry = expiry, clock = checks.clock,
    )
    return Verifiers(reader(true), reader(false))
}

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
    is JwtProblem.ClaimRefused -> "Its claim ${problem.claim} is not what is required."
    is JwtProblem.KeysUnavailable -> "The keys of the issuer cannot be read."
    JwtProblem.NotDecrypted -> "The key of this client does not decrypt it."
}

// A request of the token endpoint has a proof of the client's key, when it has one (RFC 9449, 5). It is made where the request
// has its URL: inside `at`, which is why the client is wrapped first.
// A request whose URL is not known here would go without a proof, and the issuer would answer a token that is bound to nothing:
// it is not sent.
private fun proving(http: HttpClient, proofs: Proofs?): HttpClient =
    if (proofs == null) http else http.with({ next ->
        { request ->
            val origin = request.origin ?: error("A client with a key signs the URL of each request to its issuer (RFC 9449, 4.2), and this one has a path alone: say the endpoints as whole URLs, `tokenUrl = \"https://id.example.com/token\"`.")
            proofs.send(next, request, origin, null)
        }
    })

private fun <I, A> sender(
    http: HttpClient,
    client: ClientAuthentication,
    url: String,
    endpoint: (String) -> Secured<BasicCredentials?, I, OAuthError, A>,
): suspend Raise<OAuthError>.(I) -> A {
    val basic = (client as? ClientAuthentication.Basic)?.let { BasicCredentials(formEncoded(it.id), formEncoded(it.secret)) }
    return http.at(url).let { endpoint(it.path).client(it.http) { basic } }
}

private fun audience(client: ClientAuthentication, tokenUrl: String): String? = when (client) {
    is ClientAuthentication.PrivateKeyJwt -> client.audience to true
    is ClientAuthentication.SecretJwt -> client.audience to true
    else -> null to false
}.let { [said, signs] ->
    if (!signs) null
    else said ?: tokenUrl.takeIf { url -> "://" in url }
        ?: throw IllegalArgumentException("A token that a client signs is for the issuer by its name: say the token endpoint as a whole URL, or the audience.")
}

/** The token that a client authenticates with (RFC 7523, 3): of itself, about itself, for the issuer, for a short time and for one use. */
private suspend fun assertion(id: String, key: SigningKey, lifetime: Duration, clock: Clock, audience: String): String {
    val now = clock.now().epochSeconds
    val claims = buildJsonObject {
        put("iss", id)
        put("sub", id)
        put("aud", audience)
        put("jti", random())
        put("iat", now)
        put("exp", now + lifetime.inWholeSeconds)
    }
    return Jwt.sign(JsonObject.serializer(), claims, key)
}

/**
 * `at_hash` of an ID token is the left half of the hash of the access token that came with it, with the hash of the algorithm that
 * signed the ID token (OpenID Connect Core, 3.1.3.6): an access token of another answer does not pass with it.
 */
private suspend fun accessTokenHash(idToken: String, accessToken: String): String? {
    val hash = when (header(idToken)?.get("alg").let { (it as? JsonPrimitive)?.content }) {
        "HS256", "RS256", "PS256", "ES256" -> SHA256
        "HS384", "RS384", "PS384", "ES384" -> SHA384
        // Ed25519 signs over SHA-512.
        "HS512", "RS512", "PS512", "ES512", "EdDSA", "Ed25519" -> SHA512
        else -> return null
    }
    val digest = CryptographyProvider.Default.get(hash).hasher().hash(accessToken.encodeToByteArray())
    return base64Url.encode(digest.copyOf(digest.size / 2))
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
    introspectionUrl: String?,
    pushedAuthorizationUrl: String?,
    jwksUrl: String?,
    idTokens: IdTokenChecks,
    plainHttp: PlainHttpHosts,
    proofs: Proofs?,
): Endpoints {
    require(jwksUrl == null || issuer != null) { "Keys are those of an issuer, and none is said: an ID token says whose it is." }
    for ([name, url] in ["revocation" to revocationUrl, "device authorization" to deviceAuthorizationUrl, "introspection" to introspectionUrl, "pushed authorization request" to pushedAuthorizationUrl]) {
        if (url != null && "://" in url) unsafe(url, plainHttp)?.let { throw IllegalArgumentException("The $name endpoint $it") }
    }
    if (authorizationUrl != null) unsafe(authorizationUrl, plainHttp)?.let { throw IllegalArgumentException("The authorization endpoint $it") }
    // TLS, because the secret of the client and its tokens go there (RFC 6749, 3.2). A path is of the origin of `http`, which the caller chose.
    if ("://" in tokenUrl) unsafe(tokenUrl, plainHttp)?.let { throw IllegalArgumentException("The token endpoint $it") }
    require(!issuerInRedirect || issuer != null) { "issuerInRedirect compares with an issuer, and none is said." }
    require(pushedAuthorizationUrl == null || authorizationUrl != null) { "A login is pushed and then started at the authorization endpoint, and none is said." }
    return Endpoints(
        sender(proving(http, proofs), client, tokenUrl, ::tokenAnswers), authorizationUrl, issuerInRedirect, null, audience(client, tokenUrl),
        revocationUrl?.let { sender(http, client, it, ::revocations) }, deviceAuthorizationUrl?.let { sender(http, client, it, ::deviceAuthorizations) },
        introspectionUrl?.let { sender(http, client, it, ::introspections) },
        pushedAuthorizationUrl?.let { sender(http, client, it, ::pushedAuthorizations) },
        jwksUrl?.let { verifier(http, client, issuer!!, it, idTokens, plainHttp) },
    )
}

context(raise: Raise<OAuthProblem>)
private fun read(
    http: HttpClient,
    client: ClientAuthentication,
    metadata: IssuerMetadata,
    plainHttp: PlainHttpHosts,
    idTokens: IdTokenChecks,
    pushed: PushedRequests,
    proofs: Proofs?,
): Endpoints {
    val tokenUrl = metadata.tokenEndpoint ?: raise.raise(BadResponse("The metadata of ${metadata.issuer} has no token_endpoint."))
    // The document is the issuer's word on where a secret is sent, so its URLs are held to what the standard asks (RFC 6749, 3.1 and 3.2).
    if ("://" !in tokenUrl) raise.raise(BadResponse("The token_endpoint of ${metadata.issuer} is no whole URL: `$tokenUrl`."))
    unsafe(tokenUrl, plainHttp)?.let { raise.raise(BadResponse("The token_endpoint of ${metadata.issuer} $it")) }
    metadata.authorizationEndpoint?.let { url -> unsafe(url, plainHttp)?.let { raise.raise(BadResponse("The authorization_endpoint of ${metadata.issuer} $it")) } }
    // A client without a secret is never refused by this list: Google and Microsoft take one and do not list `none`.
    val method = method(client)
    // Each endpoint says its own ways (RFC 8414, 2), and a resource server that only asks about tokens is known at the
    // introspection endpoint alone. So a client is refused here when no endpoint takes its way, and at an endpoint when that one does not.
    val anywhere = metadata.clientAuthentications + metadata.introspectionAuthentications.orEmpty() + metadata.revocationAuthentications.orEmpty()
    if (method != null && method !in anywhere) {
        raise.raise(BadResponse("${metadata.issuer} takes $anywhere of a client, and not $method."))
    }
    // Without `S256` a login would have no challenge that holds (RFC 7636, 4.2). An issuer that does not say is taken to have it.
    if (metadata.codeChallenges.isNotEmpty() && "S256" !in metadata.codeChallenges) {
        raise.raise(BadResponse("${metadata.issuer} takes the code challenges ${metadata.codeChallenges}, and not S256."))
    }
    // Endpoints that take the secret of the client, or one of its tokens.
    fun <I, A> other(name: String, url: String?, endpoint: (String) -> Secured<BasicCredentials?, I, OAuthError, A>) = url?.let {
        if ("://" !in it) raise.raise(BadResponse("The $name of ${metadata.issuer} is no whole URL: `$it`."))
        unsafe(it, plainHttp)?.let { why -> raise.raise(BadResponse("The $name of ${metadata.issuer} $why")) }
        sender(http, client, it, endpoint)
    }
    // A login is pushed to an issuer that takes it, unless the client was told otherwise: then one that takes nothing else,
    // or one that does not take it at all, is found here and not by a user in the middle of a login (RFC 9126, 5).
    val push = when (pushed) {
        PushedRequests.Never -> {
            if (metadata.pushedRequestsRequired) raise.raise(BadResponse("${metadata.issuer} takes only logins that are pushed (RFC 9126, 5), and this client was told to push none."))
            null
        }
        PushedRequests.WhenOffered -> {
            if (metadata.pushedRequestsRequired && metadata.pushedAuthorizationEndpoint == null) {
                raise.raise(BadResponse("${metadata.issuer} takes only logins that are pushed (RFC 9126, 5), and its metadata has no pushed_authorization_request_endpoint."))
            }
            metadata.pushedAuthorizationEndpoint
        }
        PushedRequests.Always ->
            metadata.pushedAuthorizationEndpoint ?: raise.raise(BadResponse("The metadata of ${metadata.issuer} has no pushed_authorization_request_endpoint, and this client pushes every login."))
    }
    val noKeys = metadata.jwksUri.let { url ->
        when {
            url == null -> "The metadata of ${metadata.issuer} has no jwks_uri, so the ID token of a login with `openid` cannot be checked."
            "://" !in url -> "The jwks_uri of ${metadata.issuer} is no whole URL: `$url`."
            else -> unsafe(url, plainHttp)?.let { why -> "The jwks_uri of ${metadata.issuer} $why" }
        }
    }
    return Endpoints(
        sender(proving(http, proofs), client, tokenUrl, ::tokenAnswers), metadata.authorizationEndpoint, metadata.issuerInRedirect, metadata, audience(client, tokenUrl),
        other("revocation_endpoint", metadata.revocationEndpoint, ::revocations), other("device_authorization_endpoint", metadata.deviceAuthorizationEndpoint, ::deviceAuthorizations),
        other("introspection_endpoint", metadata.introspectionEndpoint, ::introspections),
        other("pushed_authorization_request_endpoint", push, ::pushedAuthorizations),
        // Keys that cannot be used are no reason to refuse a client that asks for no ID token: a login with `openid` is told why.
        if (noKeys == null) verifier(http, client, metadata.issuer, metadata.jwksUri!!, idTokens, plainHttp) else null,
        noKeys,
    )
}

// The name of this client's way of saying who it is, in the metadata of an issuer (RFC 8414, 2). A client without a secret says nothing.
private fun method(client: ClientAuthentication): String? = when (client) {
    is ClientAuthentication.Basic -> "client_secret_basic"
    is ClientAuthentication.Post -> "client_secret_post"
    is ClientAuthentication.Public -> null
    is ClientAuthentication.PrivateKeyJwt -> "private_key_jwt"
    is ClientAuthentication.SecretJwt -> "client_secret_jwt"
}

// An absolute URI without a fragment (RFC 8707, 2): `https://api.example.com/v1`, `urn:example:api`.
private fun resourceIndicator(resource: String) {
    require(absoluteUri(resource) && '#' !in resource) { "A resource is an absolute URI without a fragment (RFC 8707, 2), and this is `$resource`." }
}

// `scheme ":" hier-part [ "?" query ] [ "#" fragment ]` (RFC 3986, 3): each part has the characters that it may have, and
// every `%` is before two hex digits. An authority is `[ userinfo "@" ] host [ ":" port ]`, where a host in brackets is an
// address (3.2.2) and a port is digits (3.2.3). Brackets are nowhere else.
internal fun absoluteUri(text: String): Boolean {
    val scheme = text.substringBefore(':', "")
    if (scheme.isEmpty() || scheme[0] !in 'a'..'z' && scheme[0] !in 'A'..'Z' || !scheme.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "+-." }) return false
    var rest = text.substring(scheme.length + 1)
    if (rest.isEmpty()) return false
    val fragment = rest.substringAfter('#', "")
    rest = rest.substringBefore('#')
    val query = rest.substringAfter('?', "")
    rest = rest.substringBefore('?')
    var path = rest
    if (rest.startsWith("//")) {
        val authority = rest.substring(2).substringBefore('/')
        path = rest.substring(2 + authority.length)
        val server = authority.substringAfterLast('@')
        if ('@' in authority && !characters(authority.substringBeforeLast('@'), ":")) return false
        val host: String
        val port: String
        if (server.startsWith('[')) {
            val end = server.indexOf(']')
            if (end < 0) return false
            host = server.substring(1, end)
            if (host.isEmpty() || !host.all { hex(it) || it in ":.v" || it in "-._~!$&'()*+,;=" }) return false
            val after = server.substring(end + 1)
            if (after.isNotEmpty() && !after.startsWith(':')) return false
            port = after.removePrefix(":")
        } else {
            host = server.substringBefore(':')
            port = server.substringAfter(':', "")
            if (server.count { it == ':' } > 1 || !characters(host, "")) return false
        }
        if (!port.all { it in '0'..'9' }) return false
    }
    return characters(path, ":@/") && characters(query, ":@/?") && characters(fragment, ":@/?")
}

// Unreserved, sub-delims and escapes (RFC 3986, 2), and [more].
private fun characters(text: String, more: String): Boolean {
    for ([index, char] in text.withIndex()) {
        when {
            char == '%' -> if (index + 2 >= text.length || !hex(text[index + 1]) || !hex(text[index + 2])) return false
            char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~!$&'()*+,;=" || char in more -> Unit
            else -> return false
        }
    }
    return true
}

private fun hex(char: Char): Boolean = char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'

private val RESERVED = listOf("response_type", "client_id", "redirect_uri", "state", "code_challenge", "code_challenge_method", "scope", "dpop_jkt")

private val base64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

// 32 bytes are 43 letters of base64url: the shortest verifier that the standard allows, and the one that it recommends (RFC 7636, 4.1).
internal fun random(): String = base64Url.encode(CryptographyRandom.nextBytes(32))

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
