package http.oidc

import arrow.core.raise.Raise
import arrow.core.raise.recover
import kotlin.time.Duration.Companion.seconds
import http.oauth.forgetOf
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import http.PlainHttpHosts
import http.Authentication
import http.Endpoint
import http.Field
import http.Header
import http.HttpClient
import http.Login
import http.Method
import http.Method.GET
import http.Method.POST
import http.Pair
import http.MediaType
import http.Parts
import http.QueryParameters
import http.Rejected
import http.Request
import http.Route
import http.Status
import http.StepUp
import http.UnexpectedStatus
import http.bytes
import http.case
import http.client
import http.form
import http.json
import http.oauth.Authorization
import http.oauth.BadIdToken
import http.oauth.BadResponse
import http.oauth.Callback
import http.oauth.ClientAuthentication
import http.oauth.IdTokenChecks
import http.oauth.LoginClient
import http.oauth.OAuthClient
import http.oauth.OAuthError
import http.oauth.OAuthProblem
import http.oauth.PushedRequests
import io.github.nomisrev.jwt.SigningKey
import http.oauth.SeenOnce
import http.oauth.SessionOwner
import http.oauth.firstOf
import http.oauth.Sessions
import http.oauth.Tokens
import http.oauth.at
import http.ok
import http.optional
import http.secured
import http.server
import http.setCookies
import http.target
import http.text
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.decodeToString
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant
import kotlinx.serialization.serializer
import kotlin.time.Duration
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

// What a provider says of one user is small: as its metadata and its keys, an answer is read up to here.
private const val USERINFO_LIMIT = 256L * 1024

/**
 * The tokens of a login with OpenID Connect, and the [claims] of its ID token. There is no other way to them than the check of
 * [OpenIdClient]: claims that are here were signed by the issuer, for this client and for this login.
 *
 * [subject] is who the user is at the issuer, and [sessionId] the session there, when the issuer says one: a logout that the issuer
 * tells of names one of the two ([OpenIdClient.backChannelLogout]).
 */
class OpenIdTokens<out C> internal constructor(
    val tokens: Tokens,
    val claims: C,
    val subject: String,
    val sessionId: String?,
    /** How and when the user logged in at the provider, as far as the ID token says: its `acr` and `auth_time` (OpenID Connect Core, 2). A session keeps it for the endpoints with a `StepUp`. */
    val login: Login = Login(),
) {
    override fun toString(): String = "OpenIdTokens(claims=$claims)"
}

/**
 * A logout that the issuer tells of (OpenID Connect Back-Channel Logout 1.0, 2.4): the sessions of [subject] are over, or the one
 * session [sessionId]; one of the two is there. [id] is new for each, for an application that wants to take each once.
 */
data class LogoutToken(val subject: String?, val sessionId: String?, val id: String)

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

/** Whether the provider asks the user anything at a login (OpenID Connect Core, 3.1.2.1). */
enum class Prompt(val text: String) {
    /** Nothing is shown: the login ends at once, with tokens or with an error such as `login_required`. */
    None("none"),

    /** The user logs in again, also when logged in at the provider. */
    Login("login"),

    /** The user is asked to consent again. */
    Consent("consent"),

    /** The user chooses which account to use. */
    SelectAccount("select_account"),
}

/** How the provider shows its pages (OpenID Connect Core, 3.1.2.1). */
enum class Display(val text: String) { Page("page"), Popup("popup"), Touch("touch"), Wap("wap") }

// The parameters of a login that [OpenIdClient.authorization] names.
private val TYPED = ["prompt", "max_age", "acr_values", "login_hint", "id_token_hint", "display", "ui_locales"]

/**
 * A client of an OpenID provider: the login of [OAuthClient], whose ID token is checked, and the claims of the user out of it.
 *
 * ```
 * val google = OpenIdClient<StandardClaims>(http, "https://accounts.google.com", ClientAuthentication.Basic(id, secret))
 * val login = OAuthLogin(google, "https://app.example.com/callback", sessions, scopes = ["email"])
 * routes(login.start(), login.callback { signedIn -> User(signedIn.subject, signedIn.claims.email) }, google.logout(sessions))
 * ```
 *
 * The provider is asked where its endpoints and its keys are (OpenID Connect Discovery, 4), by the first call that needs them, as
 * [OAuthClient] does; [discover] asks now. A login always asks for `openid`, and has a nonce.
 *
 * The check of an ID token is [OAuthClient.idTokenClaims], and [idTokens] says its algorithms, its leeway and its clock.
 */
class OpenIdClient<C> private constructor(
    private val http: HttpClient,
    val issuer: String,
    private val claims: DeserializationStrategy<C>,
    private val plainHttp: PlainHttpHosts,
    /** The OAuth 2 client of the same provider: [OAuthClient.refresh], [OAuthClient.revoke], and what else has no claims in it. */
    val oauth: OAuthClient,
    private val required: List<Pair<String, (C) -> Boolean>>,
    private val clock: Clock,
    private val leeway: Duration,
) : LoginClient<OpenIdTokens<C>> {
    constructor(
        http: HttpClient,
        issuer: String,
        client: ClientAuthentication,
        claims: DeserializationStrategy<C>,
        plainHttp: PlainHttpHosts = [],
        idTokens: IdTokenChecks = IdTokenChecks(),
        pushed: PushedRequests = PushedRequests.WhenOffered,
        dpop: SigningKey? = null,
    ) : this(http, issuer, claims, plainHttp, OAuthClient(http, issuer, client, plainHttp, idTokens, pushed, dpop), emptyList(), idTokens.clock, idTokens.leeway)

    /**
     * This client, which also refuses an ID token whose claims [accepts] does not take, with a [BadIdToken] that names [claim]:
     * `openId.require("email_verified") { it.emailVerified }`. It is asked of the ID token of every login and refresh of this
     * client, and not of what the UserInfo endpoint says. What only some logins need, such as the `acr` of a login that asked
     * for one, is read from the claims where that login ends.
     *
     * It is the same provider and the same [oauth]: what was read of the provider is not read again.
     */
    fun require(claim: String, accepts: (C) -> Boolean): OpenIdClient<C> =
        OpenIdClient(http, issuer, claims, plainHttp, oauth, required + (claim to accepts), clock, leeway)

    // A provider has keys (OpenID Connect Discovery, 3): one without them is told as what it is, before a login asks for `openid`.
    context(raise: Raise<OAuthProblem>)
    private suspend fun provider() = oauth.metadata()!!.also {
        val keys = it.jwksUri ?: raise.raise(BadResponse("The metadata of $issuer has no jwks_uri (OpenID Connect Discovery, 3)."))
        raise.endpoint("jwks_uri", keys)
    }

    // The document is the provider's word on where things are, and its URLs are held to `https` as the token endpoint is.
    private fun Raise<OAuthProblem>.endpoint(name: String, url: String, http: HttpClient = this@OpenIdClient.http): HttpClient = try {
        http.at(url, plainHttp)
    } catch (e: IllegalArgumentException) {
        raise(BadResponse("The $name of $issuer is refused: ${e.message}"))
    }

    /** Reads the metadata of the provider now, when it was not read yet: at the start of an application, to find a wrong setup there. */
    context(_: Raise<OAuthProblem>)
    suspend fun discover(): OpenIdClient<C> = also { provider() }

    /** Starts a login as [OAuthClient.authorization] does, with the scope `openid` and so with a nonce (OpenID Connect Core, 3.1.2.1). */
    context(_: Raise<OAuthProblem>)
    override suspend fun authorization(redirectUri: String, scopes: Set<String>, parameters: QueryParameters): Authorization {
        // One way to say each: a name that [authorization] has a parameter for is not also written as text.
        val typed = TYPED.filter { it in parameters }
        require(typed.isEmpty()) { "The parameters $typed of a login are said with the parameters of `authorization` that are named for them." }
        return started(redirectUri, scopes, parameters)
    }

    /**
     * Starts a login with what OpenID Connect lets a client ask of it (OpenID Connect Core, 3.1.2.1), each by its name. What
     * another standard or the provider adds goes in [parameters]: `resource`, `claims`.
     *
     * - [prompt]: whether the provider asks the user to log in or to consent again. [Prompt.None] shows nothing, and the login
     *   ends in an [OAuthError] such as `login_required` when it cannot; it goes with no other, an [IllegalArgumentException].
     * - [maxAge]: the user logged in at the provider no longer ago, or does so again. This is the one that is checked: the ID token
     *   says when in `auth_time`, and [exchange] refuses one that does not say or that is older (3.1.3.7, 13).
     * - [acrValues]: how the user is to be authenticated, the preferred first. The provider may answer another, and what it
     *   answered is the `acr` of the claims: whether that is enough is the application's to say (3.1.3.7, 12).
     * - [loginHint]: who is about to log in, as an e-mail address or what the provider takes. [idTokenHint]: an ID token of the
     *   user from before, for a login without a prompt.
     * - [display] and [uiLocales]: how the provider shows its pages, and in which languages, the preferred first.
     */
    context(_: Raise<OAuthProblem>)
    suspend fun authorization(
        redirectUri: String,
        scopes: Set<String> = emptySet(),
        prompt: Set<Prompt> = emptySet(),
        maxAge: Duration? = null,
        acrValues: List<String> = emptyList(),
        loginHint: String? = null,
        idTokenHint: String? = null,
        display: Display? = null,
        uiLocales: List<String> = emptyList(),
        parameters: QueryParameters = [],
    ): Authorization {
        val typed = TYPED.filter { it in parameters }
        require(typed.isEmpty()) { "The parameters $typed of a login are said with the parameters of `authorization` that are named for them." }
        require(Prompt.None !in prompt || prompt.size == 1) { "A login with the prompt `none` has no other prompt (OpenID Connect Core, 3.1.2.1): $prompt." }
        require(maxAge == null || !maxAge.isNegative()) { "max_age is a time that is not negative, and this is $maxAge." }
        // The values of a list have a space between them, so one has none.
        for (value in acrValues + uiLocales) require(value.isNotEmpty() && ' ' !in value) { "A value of acr_values or of ui_locales is a word without a space: `$value`." }
        var said: QueryParameters = []
        if (prompt.isNotEmpty()) said += "prompt" to prompt.joinToString(" ") { it.text }
        if (maxAge != null) said += "max_age" to maxAge.inWholeSeconds.toString()
        if (acrValues.isNotEmpty()) said += "acr_values" to acrValues.joinToString(" ")
        if (loginHint != null) said += "login_hint" to loginHint
        if (idTokenHint != null) said += "id_token_hint" to idTokenHint
        if (display != null) said += "display" to display.text
        if (uiLocales.isNotEmpty()) said += "ui_locales" to uiLocales.joinToString(" ")
        return started(redirectUri, scopes, said + parameters)
    }

    context(_: Raise<OAuthProblem>)
    private suspend fun started(redirectUri: String, scopes: Set<String>, parameters: QueryParameters): Authorization {
        provider()
        return oauth.authorization(redirectUri, setOf("openid") + scopes, parameters)
    }

    /** Ends the login as [OAuthClient.exchange] does, which checks its ID token, and reads the claims of that token. */
    context(raise: Raise<OAuthProblem>)
    override suspend fun exchange(authorization: Authorization, callback: Callback): OpenIdTokens<C> {
        // A login that this client did not start has no nonce to compare with.
        val nonce = authorization.nonce ?: raise.raise(BadIdToken("The login was started without a nonce."))
        val tokens = oauth.exchange(authorization, callback)
        return signedIn(tokens, nonce) ?: raise.raise(BadResponse("The answer of the token endpoint has no id_token (OpenID Connect Core, 3.1.3.3)."))
    }

    override fun owner(result: OpenIdTokens<C>): SessionOwner = SessionOwner(issuer, result.subject, result.sessionId)

    override fun login(result: OpenIdTokens<C>): Login = result.login

    /** Starts a login that asks for what [stepUp] says, with `acr_values` and `max_age` (OpenID Connect Core, 3.1.2.1). */
    context(_: Raise<OAuthProblem>)
    override suspend fun authorization(redirectUri: String, scopes: Set<String>, parameters: QueryParameters, stepUp: StepUp): Authorization =
        authorization(redirectUri, scopes, acrValues = stepUp.acr, maxAge = stepUp.maxAge, parameters = parameters)

    /**
     * [tokens] with the claims of their ID token, or `null` when they have none: for the tokens of [OAuthClient.refresh], to which a
     * provider may add a new ID token (OpenID Connect Core, 12.2). [nonce] is the one of the login, and `null` after a refresh.
     * [subject] is the user of the login that was refreshed: a new ID token is about the same one (12.2), or it is a [BadIdToken].
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun signedIn(tokens: Tokens, nonce: String? = null, subject: String? = null): OpenIdTokens<C>? {
        val payload = oauth.idTokenClaims(tokens.idToken ?: return null, nonce)
        if (subject != null && payload.string("sub") != subject) raise.raise(BadIdToken("It is about another user than the login (OpenID Connect Core, 12.2)."))
        val at = (payload["auth_time"] as? JsonPrimitive)?.content?.toLongOrNull()?.let { Instant.fromEpochSeconds(it) }
        return OpenIdTokens(tokens, accepted(decoded(payload)), payload.string("sub")!!, payload.string("sid"), Login(payload.string("acr"), at))
    }

    /** The claims of [idToken], checked: [OAuthClient.idTokenClaims]. */
    context(_: Raise<OAuthProblem>)
    suspend fun claims(idToken: String, nonce: String?): C = accepted(decoded(oauth.idTokenClaims(idToken, nonce)))

    context(raise: Raise<OAuthProblem>)
    private fun accepted(read: C): C {
        for ([claim, accepts] in required) if (!accepts(read)) raise.raise(BadIdToken("Its claim $claim is not what is required."))
        return read
    }

    // Not the decoder's message: it quotes the claim that it could not read.
    context(raise: Raise<OAuthProblem>)
    private fun decoded(payload: JsonObject, otherwise: OAuthProblem = BadIdToken("Its claims are not the ones of the class that reads them.")): C = try {
        claimsJson.decodeFromJsonElement(claims, payload)
    } catch (_: SerializationException) {
        raise.raise(otherwise)
    }

    /**
     * What the provider says of the user now, at its UserInfo endpoint (OpenID Connect Core, 5.3): the claims of the scopes that
     * [accessToken] has, for a provider that puts few of them in the ID token. [subject] is the user of the ID token, and an answer
     * about another user is refused (5.3.4): it is of another login.
     *
     * A token that the provider no longer takes is the [OAuthError] `invalid_token` (RFC 6750, 3.1). An answer that the provider
     * signs, `application/jwt`, is checked as its ID token is: its keys, its `iss`, and this client in its `aud` (5.3.2 and 5.3.4).
     * One that is encrypted is not read.
     *
     * [tokenType] is the type that the provider gave [accessToken]: a token that is bound to the key of the client, `DPoP`, is
     * sent as one, with its proof (RFC 9449, 7.1).
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun userInfo(accessToken: String, subject: String, tokenType: String = "Bearer"): C {
        val url = provider().userinfoEndpoint ?: raise.raise(BadResponse("$issuer has no userinfo_endpoint."))
        // The claims as JSON, or as a token that the provider signed (5.3.2): the type of the answer says which.
        val claims = bytes(MediaType.Application.Json).transform({ it to false }, { it.first }) or
            bytes(MediaType("application/jwt")).transform({ it to true }, { it.first })
        val ask: suspend Raise<Status.Unauthorized>.(String) -> Pair<ByteString, Boolean> =
            Endpoint(GET, "", ok(claims.limit(USERINFO_LIMIT)), case(Status.Unauthorized)) { Header.string("Authorization") }
                .client(raise.endpoint("userinfo_endpoint", url, oauth.proving(http)))
        val notClaims = BadResponse("The answer of the UserInfo endpoint is not the JSON of claims (OpenID Connect Core, 5.3.2).")
        val [body, signed] = try {
            recover<Status.Unauthorized, Pair<ByteString, Boolean>>({ ask("${if (tokenType.equals("DPoP", ignoreCase = true)) "DPoP" else "Bearer"} $accessToken") }) { raise.raise(OAuthError("invalid_token")) }
        } catch (e: UnexpectedStatus) {
            raise.raise(BadResponse("The UserInfo endpoint answered ${e.status.code}."))
        } catch (_: Rejected) {
            raise.raise(notClaims)
        }
        val answer = if (signed) {
            // What is wrong with it is of the answer of the provider, and not of a login.
            recover<OAuthProblem, JsonObject>({ oauth.signedClaims(body.decodeToString().trim(), expires = false) }) { problem ->
                raise.raise(if (problem is BadIdToken) BadResponse("The signed answer of the UserInfo endpoint is refused: ${problem.reason}") else problem)
            }
        } else {
            try {
                Json.parseToJsonElement(body.decodeToString()) as? JsonObject ?: raise.raise(notClaims)
            } catch (_: SerializationException) {
                raise.raise(notClaims)
            }
        }
        if (answer.string("sub") != subject) raise.raise(BadResponse("The UserInfo endpoint answered about another user (OpenID Connect Core, 5.3.4)."))
        return decoded(answer, BadResponse("The claims of the UserInfo endpoint are not the ones of the class that reads them."))
    }

    /** [userInfo] of the user who just logged in. */
    context(_: Raise<OAuthProblem>)
    suspend fun userInfo(signedIn: OpenIdTokens<*>): C = userInfo(signedIn.tokens.accessToken, signedIn.subject, signedIn.tokens.tokenType)

    /**
     * Where the browser of a user goes to log out at the provider as well (OpenID Connect RP-Initiated Logout 1.0, 2), or `null`
     * for a provider that has no such place. [logout] is the route that ends the session here and sends the browser there.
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

    /**
     * `POST /logout`: the session here is over, and the browser is sent to the provider to end the one there, which sends it back
     * to [returnTo]. In the place of `sessions.logout()`.
     *
     * [idToken] says the ID token of a session, when the session keeps it: `{ user -> user.idToken }`. A provider that has no logout,
     * or that cannot be asked now, is left out: the browser is sent to [otherwise], logged out here.
     * As `sessions.logout()`, only a request that has the session ends it.
     */
    fun <S> logout(sessions: Sessions<S>, path: String = "logout", returnTo: String? = null, otherwise: String = "/", idToken: (S) -> String? = { null }): Route =
        Endpoint(POST, path, case(Status.SeeOther, Parts.Pair(Header.string("Location"), setCookies))).secured(sessions.security.optional()).server(Authentication<String?, String?, Nothing>(sessions.security.optional()) { cookie -> cookie }) { cookie ->
            val session = sessions.read(cookie)
            if (session == null) {
                otherwise to emptyList()
            } else {
                // The session here ends first: whatever the provider does after it, the user is logged out of this application.
                val hint = idToken(session)
                val ended = sessions.end(cookie)
                val there = try {
                    recover<OAuthProblem, String?>({ logoutUrl(hint, returnTo) }) { null }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The metadata of the provider could not be read: a connection that fails is thrown, and not raised.
                    null
                }
                (there ?: otherwise) to listOf(ended)
            }
        }

    /**
     * What a logout token says, checked (OpenID Connect Back-Channel Logout 1.0, 2.6): the provider signed it for this client
     * ([OAuthClient.signedClaims]), it is the event of a logout, it names a user or a session, and it has no nonce, so that an
     * ID token does not pass for one. It says when it was issued and has a `jti`, as each has (2.4).
     */
    context(raise: Raise<OAuthProblem>)
    suspend fun logoutToken(token: String): LogoutToken = logout(token).first

    // With when it expires, which [OAuthClient.signedClaims] has asked for: it is remembered until then.
    context(raise: Raise<OAuthProblem>)
    private suspend fun logout(token: String): Pair<LogoutToken, Instant> {
        val payload = oauth.signedClaims(token)
        if ((payload["events"] as? JsonObject)?.get(LOGOUT_EVENT) !is JsonObject) raise.raise(BadIdToken("It is not the event of a logout."))
        // The member is not there at all (2.4): `null` is a nonce as well.
        if ("nonce" in payload) raise.raise(BadIdToken("It has a nonce, which a logout token has not."))
        val subject = payload.string("sub")
        val session = payload.string("sid")
        if (subject == null && session == null) raise.raise(BadIdToken("It names no user and no session."))
        if (payload["iat"].let { it == null || it is JsonNull }) raise.raise(BadIdToken("It does not say when it was issued."))
        val id = payload.string("jti") ?: raise.raise(BadIdToken("It has no jti."))
        val expires = (payload["exp"] as? JsonPrimitive)?.content?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: raise.raise(BadIdToken("It does not say when it expires."))
        return LogoutToken(subject, session, id) to Instant.fromEpochMilliseconds((expires * 1000).toLong())
    }

    /**
     * `POST /backchannel-logout`: the provider tells this server, and not the browser, that a user logged out there
     * (OpenID Connect Back-Channel Logout 1.0, 2.5). [ended] ends the sessions that the token names: those that were started with
     * its [LogoutToken.sessionId], or all of its [LogoutToken.subject], which the application finds in its store.
     *
     * A token is taken once, until it expires: [seen] remembers its `jti` (2.6), so that one that was read on its way does not
     * end the sessions that the user started since. With `null` it is taken for as long as it has not expired.
     * When [ended] throws, the token is forgotten again and the answer is the failure, so the provider's next try is taken.
     *
     * A token that is refused is answered with a 400 (2.8), and [ended] is not called.
     */
    fun backChannelLogout(path: String = "backchannel-logout", seen: SeenOnce? = SeenOnce.inMemory(), ended: suspend (LogoutToken) -> Unit): Route =
        Endpoint(POST, path, case(Status.Ok, Header.string("Cache-Control")), case(Status.BadRequest, text())) { form(Field.string("logout_token")) }.server { token ->
            val [logout, expires] = recover<OAuthProblem, Pair<LogoutToken, Instant>>({ logout(token) }) { raise("The logout token is refused.") }
            // For as long as it is read: until it expires, and the leeway that it is read with after that.
            if (seen != null && !seen.firstOf("logout $issuer", logout.id, clock.now(), expires + leeway + 1.seconds)) raise("The logout token is refused.")
            try {
                ended(logout)
            } catch (failed: Throwable) {
                // Nothing was ended, and the provider tells it again (2.8): that one is taken.
                withContext(NonCancellable) { seen?.forgetOf("logout $issuer", logout.id) }
                throw failed
            }
            // The answer is kept by nobody (2.8).
            "no-store"
        }

    /**
     * `POST /backchannel-logout` for [sessions] that a login of this client started ([OAuthLogin]): the sessions that the token names
     * are over, the one of its `sid`, or all of its `sub` when it names no session ([Sessions.endOf]). Nothing is written by hand.
     */
    fun backChannelLogout(sessions: Sessions<*>, path: String = "backchannel-logout", seen: SeenOnce? = SeenOnce.inMemory()): Route =
        backChannelLogout(path, seen) { logout -> sessions.endOf(issuer, logout.subject, logout.sessionId) }

    override fun toString(): String = "OpenIdClient($issuer)"
}

/** `OpenIdClient<StandardClaims>(http, "https://id.example.com", ClientAuthentication.Basic(id, secret))`. */
inline fun <reified C> OpenIdClient(
    http: HttpClient,
    issuer: String,
    client: ClientAuthentication,
    plainHttp: PlainHttpHosts = [],
    idTokens: IdTokenChecks = IdTokenChecks(),
    pushed: PushedRequests = PushedRequests.WhenOffered,
    dpop: SigningKey? = null,
): OpenIdClient<C> = OpenIdClient(http, issuer, client, serializer<C>(), plainHttp, idTokens, pushed, dpop)

private const val LOGOUT_EVENT = "http://schemas.openid.net/event/backchannel-logout"

private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

// An issuer adds claims of its own, and a class names the ones that it reads.
private val claimsJson = Json { ignoreUnknownKeys = true }
