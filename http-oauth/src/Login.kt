package http.oauth

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.Cookie
import http.SetCookie
import http.setCookies
import http.Endpoint
import http.Triple
import http.GeneratedApi
import http.Header
import http.Middleware
import http.Operation
import http.Request
import http.Response
import http.Secured
import http.StepUp
import http.target
import kotlin.time.Duration.Companion.seconds
import http.Method.GET
import http.Anywhere
import http.Output
import http.Part
import http.Parts
import http.Pair
import http.Query
import http.QueryParameters
import http.Route
import http.Status
import http.case
import http.optional
import http.record
import http.requestOrNull
import http.server
import http.text
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

// A PROTOTYPE of the building blocks over `OAuthClient`: the session of a user in a cookie, and the two routes of a login.

/** The browser is sent on, with cookies set or taken away on the way (RFC 9110, 15.4.4). */
internal class Redirect(val location: String, val cookies: List<SetCookie>)

@OptIn(GeneratedApi::class)
private val redirectHeaders: Part<Redirect, Anywhere> = record(
    "Redirect", listOf("location", "cookies"),
    listOf(Header.string("Location"), setCookies),
    take = { arrayOf(it.location, it.cookies) },
    build = { @Suppress("UNCHECKED_CAST") Redirect(it[0] as String, it[1] as List<SetCookie>) },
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
 * No login was started in this browser, or it took longer than the login is kept: its cookie is not there.
 * Not a [BadCallback]: nobody tampered, the user starts again.
 */
data object NoLogin : OAuthProblem

/**
 * The login that an endpoint asked for with a [StepUp] is not the one that the issuer gave: another class of authentication, or
 * a client that cannot tell. The user is not sent back to the endpoint, which would send the browser here again (RFC 9470, 5).
 */
data object InsufficientLogin : OAuthProblem

// What a step-up says in the query of the start of a login, as a challenge says it (RFC 9470, 3). Text that is no step-up asks for none.
private fun stepUp(acrValues: String?, maxAge: String?): StepUp? {
    val acr = acrValues?.split(' ')?.filter { it.isNotEmpty() } ?: emptyList()
    val age = maxAge?.toLongOrNull()?.takeIf { it >= 0 }?.seconds
    if (acr.isEmpty() && age == null) return null
    return try { StepUp(acr, age) } catch (_: IllegalArgumentException) { null }
}

/**
 * The login of a user at an issuer, as two routes (RFC 6749, 4.1): [start] sends the browser to the issuer, and [callback] takes it back
 * and starts the session. Between the two the login is kept as [sessions] are kept, for [lifetime], under a cookie of its own,
 * and it is used once.
 *
 * ```
 * val id = OAuthClient(http, "https://id.example.com", ClientAuthentication.Basic("app", secret))
 * val sessions = Sessions<User>(InMemorySessions())
 * val login = OAuthLogin(id, "https://app.example.com/callback", sessions)
 * routes(login.start(), login.callback { tokens -> User(tokens.accessToken) }, sessions.logout())
 * ```
 *
 * Everything that [OAuthClient.exchange] checks is checked: nothing here can be left out. To do a step by hand, use the client itself.
 *
 * [redirectUri] is the URL of the callback as the issuer knows it, and its path is where [callback] listens.
 * [name] is the name of the cookie of a login: two logins on one host, of two issuers, have two names.
 *
 * A page that asks for more than a session, a [StepUp], sends the browser through the same two routes: see [orLogin].
 *
 * [client] is an [OAuthClient], and [callback] then has its [Tokens]; or the `OpenIdClient` of `http-oidc`, and it has the claims of the
 * user as well, out of an ID token that was checked.
 */
class OAuthLogin<S, T>(
    private val client: LoginClient<T>,
    private val redirectUri: String,
    private val sessions: Sessions<S>,
    private val scopes: Set<String> = emptySet(),
    private val parameters: QueryParameters = QueryParameters.Empty,
    lifetime: Duration = 10.minutes,
    name: String = "login",
) {
    private val pending = sessions.login(name, lifetime)

    private val callbackPath: String =
        requireNotNull(requestOrNull(GET, redirectUri)) { "The redirect URI is a URL of http or https, and this is `$redirectUri`." }.path.joinToString("/")

    /**
     * `GET /login?return_to=/inbox`: the browser is sent to the issuer. After the login it lands on `return_to`, a path of this site, or on `/`.
     *
     * `acr_values` and `max_age` ask the issuer for a stronger or a more recent login, as [orLogin] writes them for an endpoint
     * with a [StepUp]. A user asks only more of their own login with them.
     */
    fun start(path: String = "login"): Route =
        Endpoint(GET, path, redirect, case(Status.BadGateway, text())) {
            Parts.Triple(Query.string("return_to").optional(), Cookie.string(pending.name).optional(), Parts.Pair(Query.string("acr_values").optional(), Query.string("max_age").optional()))
        }.server { [returnTo, before, asked] ->
            val stepUp = stepUp(asked.first, asked.second)
            // The issuer could not be asked where its login is (RFC 9110, 15.6.3).
            val authorization = recover({
                if (stepUp == null) client.authorization(redirectUri, scopes, parameters) else client.authorization(redirectUri, scopes, parameters, stepUp)
            }) { raise("The login is not available now.") }
            Redirect(authorization.url, listOf(pending.set(PendingLogin(authorization, local(returnTo), stepUp?.acr ?: emptyList()), before)))
        }

    /**
     * A page that only a user sees sends a browser without a session to log in, and back: `page.server(users) { … }.around(login.orLogin())`.
     * A `GET` that says it reads HTML and is answered with a 401 is sent to [start], which is at [path], with the page as `return_to`.
     *
     * A page that asks for a [StepUp] sends what it asks for along, so a session whose login falls short is sent to log in again
     * as that page needs it (RFC 9470, 4), and so is a browser without a session. The login that comes back is checked: after
     * `max_age` the ID token says when the user logged in ([OAuthClient.exchange]), and after `acr_values` [callback] compares
     * its class. A login that is not what was asked for ends in an [InsufficientLogin], and not at the page again.
     *
     * Any other request keeps its 401: a script is told, and it is not redirected to a page of another site.
     */
    fun orLogin(path: String = "login"): (Operation) -> Middleware = { operation ->
        val stepUp = (operation as? Secured<*, *, *, *>)?.stepUp
        var asked: QueryParameters = []
        if (stepUp != null && stepUp.acr.isNotEmpty()) asked += "acr_values" to stepUp.acr.joinToString(" ")
        stepUp?.maxAge?.let { asked += "max_age" to it.inWholeSeconds.toString() }
        val start = path.split('/').filter { it.isNotEmpty() };
        { next ->
            { request ->
                val response = next(request)
                if (response.status != Status.Unauthorized || request.method != GET || request.headers.all("Accept").none { "text/html" in it }) {
                    response
                } else {
                    Response(Status.SeeOther, headers = ["Location" to Request(GET, start, QueryParameters.Empty + ("return_to" to request.target()) + asked).target()])
                }
            }
        }
    }

    /**
     * The callback: the code is changed for tokens, [session] says what the session of the user is, and the browser is sent to where the login was started for.
     * The session is a new one: what the browser had before the login is over. It is kept with who the user is at the issuer, when
     * the client knows ([LoginClient.owner]), so that a logout that the issuer tells of finds it.
     *
     * A login that fails is answered with [failed]: a 400 with a text by default. [session] can refuse a user too, by raising.
     */
    fun callback(failed: (OAuthProblem) -> String = ::describe, session: suspend Raise<OAuthProblem>.(T) -> S): Route =
        Endpoint(GET, callbackPath, redirect, case(Status.BadRequest, text())) {
            Parts.Triple(callback, Cookie.string(pending.name).optional(), sessions.cookie.optional())
        }.server { [callback, cookie, before] ->
            recover({
                val login = pending.read(cookie) ?: raise(NoLogin)
                val tokens = client.exchange(login.authorization, callback)
                // The issuer may give another class than the ones asked for: `acr_values` is a wish to it (OpenID Connect Core, 3.1.2.1).
                if (login.acr.isNotEmpty() && client.login(tokens)?.acr !in login.acr) raise(InsufficientLogin)
                val user = session(tokens)
                Redirect(login.returnTo, listOf(pending.clear(cookie), sessions.start(user, before, client.owner(tokens))))
            }) { problem -> raise(failed(problem)) }
        }
}

/** What a user is told of a login that failed. No code and no token is in it. */
fun describe(problem: OAuthProblem): String = when (problem) {
    is NoLogin -> "The login took too long, or was not started in this browser. Start again."
    is BadCallback -> "This is not the answer to your login. Start again."
    is OAuthError -> if (problem.error == OAuthError.ACCESS_DENIED) "The login was refused." else "The login failed: ${problem.error}."
    is InsufficientLogin -> "The login is not the one that this page asks for."
    is BadResponse, is BadIdToken, LoginOver -> "The login failed."
}
