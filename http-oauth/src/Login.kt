package http.oauth

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.Authentication
import http.Endpoint
import http.GeneratedApi
import http.Header
import http.Method.GET
import http.Method.POST
import http.Anywhere
import http.Output
import http.Part
import http.Parts
import http.Pair
import http.Query
import http.QueryParameters
import http.Route
import http.Security
import http.Status
import http.case
import http.optional
import http.record
import http.requestOrNull
import http.server
import http.text
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer

// A PROTOTYPE of the building blocks over `OAuthClient`: the session of a user in a cookie, and the two routes of a login.

/** The browser is sent on, with cookies set or taken away on the way (RFC 9110, 15.4.4). */
internal class Redirect(val location: String, val cookies: List<String>)

@OptIn(GeneratedApi::class)
private val redirectHeaders: Part<Redirect, Anywhere> = record(
    "Redirect", listOf("location", "cookies"),
    listOf(Header.string("Location"), Header.string("Set-Cookie").list()),
    take = { arrayOf(it.location, it.cookies) },
    build = { @Suppress("UNCHECKED_CAST") Redirect(it[0] as String, it[1] as List<String>) },
)

// 303: the browser asks for the next page with a GET, whatever it asked here with.
internal val redirect: Output<Redirect> = case(Status.SeeOther, redirectHeaders)

/**
 * Only a path of this site, so that a login cannot be made to end anywhere else. A browser takes a tab and a line end out of a URL
 * before it reads it, so `/<tab>/evil.example.com` is another site to it: only visible ASCII passes.
 */
private fun local(path: String?): String =
    if (path != null && path.startsWith('/') && !path.startsWith("//") && '\\' !in path && path.all { it in '!'..'~' }) path else "/"

/**
 * The sessions of users, each kept in a cookie of its browser, sealed: see [SealedCookie]. Nothing is kept on the server, so
 * a session ends by its [lifetime] or by [logout], and not by the server forgetting it.
 *
 * ```
 * val sessions = Sessions<User>(keys)
 * val me = Endpoint(GET, "me", ok(json<User>()), apiError).secured(sessions.security)
 * me.server(sessions.authentication(ApiError.Unauthorized)) { user -> user }
 * ```
 */
class Sessions<S>(
    keys: CookieKeys,
    serializer: KSerializer<S>,
    name: String = "session",
    lifetime: Duration = 24.hours,
    secure: Boolean = true,
    clock: Clock = Clock.System,
) {
    private val cookie = SealedCookie(name, keys, serializer, lifetime, secure, SameSite.Lax, clock)

    /** What an endpoint is secured with: the cookies of the request. */
    val security: Security<String, Security.Required> = Security.apiKey(Header.string("Cookie"))

    /** The session of a request is its principal. A request without one is answered with [unauthenticated]. */
    fun <E> authentication(unauthenticated: E): Authentication<String, S, E> =
        Authentication(security, { unauthenticated }) { cookies -> cookie.read(cookies) ?: raise(unauthenticated) }

    /** The session in a `Cookie` header, or `null`. */
    suspend fun read(cookies: String?): S? = cookie.read(cookies)

    /** The cookie that starts a session, or takes the place of the one that there is. */
    suspend fun start(session: S): SetCookie = cookie.set(session)

    /** The cookie that ends the session. */
    fun end(): SetCookie = cookie.clear()

    /**
     * `POST /logout`: the session is over, and the browser is sent to [to]. A `POST`, so that no link of another site logs a user out,
     * and only of a request that has the session: the form of another site comes without it (`SameSite=Lax`), and ends nothing.
     */
    fun logout(path: String = "logout", to: String = "/"): Route =
        Endpoint(POST, path, redirect) { Header.string("Cookie").optional() }.server { cookies ->
            Redirect(to, if (cookie.read(cookies) != null) listOf(end().render()) else emptyList())
        }
}

inline fun <reified S> Sessions(keys: CookieKeys, name: String = "session", lifetime: Duration = 24.hours, secure: Boolean = true, clock: Clock = Clock.System): Sessions<S> =
    Sessions(keys, serializer<S>(), name, lifetime, secure, clock)

/**
 * No login was started in this browser, or it took longer than the login is kept: its cookie is not there.
 * Not a [BadCallback]: nobody tampered, the user starts again.
 */
data object NoLogin : OAuthProblem

/**
 * The login of a user at an issuer, as two routes (RFC 6749, 4.1): [start] sends the browser to the issuer, and [callback] takes it back
 * and starts the session. Between the two the login is kept in a cookie of the browser, sealed, for [lifetime], and taken away at the callback.
 *
 * ```
 * val app = OAuthClient.discover(http, "https://id.example.com", ClientAuthentication.Basic("app", secret))
 * val login = OAuthLogin(app, "https://app.example.com/callback", keys, scopes = ["openid"])
 * routes(login.start(), login.callback(sessions) { tokens -> User(tokens.accessToken) }, sessions.logout())
 * ```
 *
 * Everything that [OAuthClient.exchange] checks is checked: nothing here can be left out. To do a step by hand, use the client itself.
 *
 * [redirectUri] is the URL of the callback as the issuer knows it, and its path is where [callback] listens.
 */
class OAuthLogin(
    private val client: OAuthClient,
    private val redirectUri: String,
    keys: CookieKeys,
    private val scopes: Set<String> = emptySet(),
    private val parameters: QueryParameters = QueryParameters.Empty,
    lifetime: Duration = 10.minutes,
    // Over plain http, which is a developer's machine, a browser takes no `__Host-` cookie.
    secure: Boolean = redirectUri.startsWith("https://", ignoreCase = true),
    clock: Clock = Clock.System,
    /** The name of the cookie of a login. Two logins on one host, of two issuers, have two names. */
    name: String = "login",
) {
    @Serializable
    private class Pending(val authorization: Authorization, val returnTo: String)

    private val pending = SealedCookie(name, keys, Pending.serializer(), lifetime, secure, SameSite.Lax, clock)

    private val callbackPath: String =
        requireNotNull(requestOrNull(GET, redirectUri)) { "The redirect URI is a URL of http or https, and this is `$redirectUri`." }.path.joinToString("/")

    /** `GET /login?return_to=/inbox`: the browser is sent to the issuer. After the login it lands on `return_to`, a path of this site, or on `/`. */
    fun start(path: String = "login"): Route =
        Endpoint(GET, path, redirect, case(Status.BadGateway, text())) { Query.string("return_to").optional() }.server { returnTo ->
            // The issuer could not be asked where its login is (RFC 9110, 15.6.3).
            val authorization = recover({ client.authorization(redirectUri, scopes, parameters) }) { raise("The login is not available now.") }
            Redirect(authorization.url, listOf(pending.set(Pending(authorization, local(returnTo))).render()))
        }

    /**
     * The callback: the code is changed for tokens, [session] says what the session of the user is, and the browser is sent to where the login was started for.
     *
     * A login that fails is answered with [failed]: a 400 with a text by default. [session] can refuse a user too, by raising.
     */
    fun <S> callback(
        sessions: Sessions<S>,
        failed: (OAuthProblem) -> String = ::describe,
        session: suspend Raise<OAuthProblem>.(Tokens) -> S,
    ): Route =
        Endpoint(GET, callbackPath, redirect, case(Status.BadRequest, text())) { Parts.Pair(callback, Header.string("Cookie").optional()) }.server { [callback, cookies] ->
            recover({
                val login = pending.read(cookies) ?: raise(NoLogin)
                val tokens = client.exchange(login.authorization, callback)
                Redirect(login.returnTo, listOf(pending.clear().render(), sessions.start(session(tokens)).render()))
            }) { problem -> raise(failed(problem)) }
        }
}

/** What a user is told of a login that failed. No code and no token is in it. */
fun describe(problem: OAuthProblem): String = when (problem) {
    is NoLogin -> "The login took too long, or was not started in this browser. Start again."
    is BadCallback -> "This is not the answer to your login. Start again."
    is OAuthError -> if (problem.error == OAuthError.ACCESS_DENIED) "The login was refused." else "The login failed: ${problem.error}."
    is BadResponse, LoginOver -> "The login failed."
}
