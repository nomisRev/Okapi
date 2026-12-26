package http.oauth

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.Bearer
import http.Call
import http.Content
import http.DPoP
import http.HttpClient
import http.HttpHandler
import http.Method
import http.OAuth2
import http.Origin
import http.Request
import http.Response
import http.Security
import http.Status
import http.StepUp
import http.WebSocketCredential
import http.requestOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** No token could be given to a call that has no `Raise` to say so: see [AccessTokens.tokenOrThrow]. */
class OAuthException(val problem: OAuthProblem) : Exception("No access token: $problem")

/**
 * The access token of a client, kept for as long as it lives and renewed when it runs out: [OAuthClient.clientCredentialsTokens]
 * for the client itself and [OAuthClient.userTokens] for a user. It is what a client of an API is given:
 * `nettyClient("https://api.example.com").with(oauth) { tokens.tokenOrThrow() }`.
 *
 * - A token is renewed in the call that finds it run out, or about to: nothing runs in the background.
 * - Callers that find it run out together make one request of the issuer, and the others wait for it.
 * - A request that fails is not remembered: the next call asks again.
 * - A request that was sent is finished, also when its caller is cancelled: an issuer that rotates refresh tokens has spent the old one
 *   by then, and the new one must be kept (RFC 9700, 2.2.2).
 */
class AccessTokens internal constructor(
    first: Tokens?,
    obtained: Instant,
    private val margin: Duration,
    private val clock: Clock,
    private val renew: suspend context(Raise<OAuthProblem>) (Tokens?) -> Tokens,
    private val renewed: suspend (Tokens) -> Unit,
    private val proofs: Proofs? = null,
) {
    private class Kept(val tokens: Tokens, val until: Instant?)

    private val mutex = Mutex()

    // Read and written with the mutex.
    private var kept: Kept? = first?.let { keep(it, obtained) }

    // What a call reads without waiting: the tokens that are kept, once [renewed] has been told of them. A call that came while
    // they were being written to a session would otherwise use an access token whose refresh token is not kept anywhere yet.
    @Volatile
    private var published: Kept? = kept

    // An issuer that does not say how long a token lives is taken at its word: the token is used until an API refuses it (RFC 6749, 5.1), and then [forget].
    // The margin is at most half of the life of a token, or one of a minute would be asked for at every call.
    private fun keep(tokens: Tokens, obtained: Instant): Kept =
        Kept(tokens, tokens.expiresIn?.let { obtained + it.seconds - minOf(margin, it.seconds / 2) })

    private fun Kept.fresh(): Boolean = until == null || clock.now() < until

    /** The access token, renewed first when it has run out. */
    context(raise: Raise<OAuthProblem>)
    suspend fun token(): String = tokens().accessToken

    // The token with what the issuer said of it: its type says whether it is bound to the key of the client.
    context(raise: Raise<OAuthProblem>)
    private suspend fun tokens(): Tokens {
        published?.takeIf { it.fresh() }?.let { return it.tokens }
        return mutex.withLock {
            // Another caller renewed it while this one waited.
            kept?.takeIf { it.fresh() }?.let { return it.tokens }
            withContext(NonCancellable) {
                val asked = clock.now()
                val before = kept?.tokens
                val answer = renew(before)
                // An issuer that sends no new refresh token leaves the old one in use (RFC 6749, 6).
                val tokens = if (answer.refreshToken == null && before?.refreshToken != null) answer.copy(refreshToken = before.refreshToken) else answer
                // Kept first: when `renewed` throws, this call fails, and the next one still has the new refresh token.
                kept = keep(tokens, asked)
                try {
                    renewed(tokens)
                } finally {
                    published = kept
                }
                tokens
            }
        }
    }

    /** As [token], for where nothing can be raised: the credential of a client. It throws an [OAuthException] with the problem. */
    suspend fun tokenOrThrow(): String = recover({ token() }) { throw OAuthException(it) }

    /**
     * The token that is kept is no longer used, and the next call renews it: for when an API refused it before its time.
     * With [refused], the token that the API refused, nothing happens when another caller has renewed it already.
     */
    suspend fun forget(refused: String? = null) {
        mutex.withLock {
            kept = kept?.let { if (refused == null || it.tokens.accessToken == refused) Kept(it.tokens, Instant.DISTANT_PAST) else it }
            published = kept
        }
    }

    /**
     * Sends [call] with the token, and once more with a new one when the API answers a 401: it no longer takes the one that was
     * believed good, revoked or run out by a clock that is ahead (RFC 6750, 3.1). The second answer is the answer, whatever it is.
     * A token and what is said of it are chosen in one step, as the libraries that this was compared with do: nothing is read back from a request.
     */
    internal suspend fun send(call: Call<String>, origin: Origin?): Response {
        val first = recover({ tokens() }) { throw OAuthException(it) }
        // A body that is a stream is sent once.
        var once = false
        val response = call.send(first.accessToken) { handler -> { request -> once = request.body is Content.Stream; proved(handler, request, first, origin) } }
        if (response.status != Status.Unauthorized || once || response.body is Content.Stream) return response
        // The token is good, and its login is not: a renewed token has the same login behind it (RFC 9068, 2.2.1), so only the user can answer this.
        if (StepUp.asked(response.headers) != null) return response
        // Another call may have renewed it already: then that token is tried, and the issuer is not asked again.
        forget(first.accessToken)
        // When no new token can be had, the call is answered what the API said.
        val second = recover<OAuthProblem, Tokens?>({ tokens() }) { null } ?: return response
        return call.send(second.accessToken) { handler -> { request -> proved(handler, request, second, origin) } }
    }

    internal suspend fun handshake(security: Security<String, Security.Kind>): WebSocketCredential<String> {
        val token = recover({ tokens() }) { throw OAuthException(it) }
        val value = token.accessToken
        // RFC 6749, 7.1. A persisted token can have a type this client does not understand.
        if (token.tokenType.equals("Bearer", ignoreCase = true)) return WebSocketCredential(value)
        check(token.tokenType.equals("DPoP", ignoreCase = true)) { "Unknown WebSocket access token type" }
        // RFC 9449, 7.1. Only a direct Authorization scheme can encode a bound token here.
        // A transformed security could also write it into a query parameter or another header.
        check(security === Bearer || security is OAuth2 || security is DPoP) {
            "A bound WebSocket token needs a bearer, OAuth 2 or DPoP security"
        }
        // RFC 9449, 4.2. Sign the GET or extended CONNECT chosen by the engine (RFC 8441, 5).
        val signer = checkNotNull(proofs) { "A bound WebSocket token needs its DPoP signing key" }
        return WebSocketCredential(value) { request ->
            signer.prepare(request, checkNotNull(request.origin), value).headers
        }
    }

    // A token that the issuer bound to the key of the client goes as `Authorization: DPoP` with a proof of that key about the
    // request (RFC 9449, 7.1), and once more with the nonce of an API that asks for one (9). Any other goes as the security wrote it.
    private suspend fun proved(handler: HttpHandler, request: Request, tokens: Tokens, origin: Origin?): Response {
        if (proofs != null && tokens.tokenType.equals("DPoP", ignoreCase = true)) {
            val at = request.origin ?: origin
                ?: error("A token that is bound to a key is sent with a proof that says the URL of the call (RFC 9449, 4.2): say the origin of the API, `with(oauth, tokens, Origin(\"https://api.example.com\"))`.")
            return proofs.send(handler, request, at, tokens.accessToken)
        }
        // An API of bound tokens alone takes no other (7.1), and the issuer gave this client one: nothing that is sent would be taken.
        check(request.headers["Authorization"]?.startsWith("DPoP ", ignoreCase = true) != true) {
            "The issuer gave a token of the type ${tokens.tokenType}, which is bound to no key, and this API takes only tokens that are (RFC 9449, 7.1): give the client a key, `dpop`, or ask the issuer why it binds nothing."
        }
        return handler(request)
    }
}

/**
 * The access token ran out, and nothing renews it: the issuer gave no refresh token. The user logs in again.
 * A refresh token that the issuer no longer takes is the [OAuthError] `invalid_grant` that it answers, and means the same.
 */
data object LoginOver : OAuthProblem

/** Tokens are renewed this long before the issuer's time is over, for the clock of the API and the time that a call takes. */
internal val MARGIN: Duration = 60.seconds

/**
 * The token of the client itself (RFC 6749, 4.4), asked at the first call and again when it runs out.
 * It is renewed [margin] before its time is over. [resources] are the APIs that it is for (RFC 8707, 2.2): see [OAuthClient.clientCredentials].
 */
fun OAuthClient.clientCredentialsTokens(
    scopes: Set<String> = emptySet(),
    resources: List<String> = emptyList(),
    margin: Duration = MARGIN,
    clock: Clock = Clock.System,
): AccessTokens = AccessTokens(null, clock.now(), margin, clock, { clientCredentials(scopes, resources) }, { }, proofs)

/**
 * The tokens of a user, as a login gave them: `app.userTokens(app.exchange(login, callback))`. The access token is renewed with the
 * refresh token (RFC 6749, 6) when it runs out, and [renewed] is told the new tokens before any call uses them: it is where an application
 * writes them to the session of the user, because an issuer that rotates refresh tokens takes each of them once (RFC 9700, 2.2.2).
 *
 * [obtained] is when the issuer answered [tokens]: `expires_in` counts from then. It is asked for, and not taken to be now, because
 * tokens that come out of a session are older than they look. Keep it with them.
 *
 * [resources] are the APIs that a renewed token is for, out of those that the login asked for (RFC 8707, 2.2).
 */
fun OAuthClient.userTokens(
    tokens: Tokens,
    obtained: Instant,
    margin: Duration = MARGIN,
    clock: Clock = Clock.System,
    resources: List<String> = emptyList(),
    renewed: suspend (Tokens) -> Unit = { },
): AccessTokens = AccessTokens(tokens, obtained, margin, clock, { before ->
    refresh(before?.refreshToken ?: contextOf<Raise<OAuthProblem>>().raise(LoginOver), resources = resources)
}, renewed, proofs)

/**
 * This client with the token of [tokens] as the credential of [security]: `nettyClient("https://api.example.com").with(oauth, tokens)`.
 *
 * - A call of an endpoint that is secured with [security] sends the token, renewed first when it has run out. It fails with an
 *   [OAuthException] when no token can be had. Where a call has a `Raise<OAuthProblem>` of its own, the credential can raise
 *   there instead: `client.with(oauth) { tokens.token() }`, for calls that are made inside that `Raise`.
 * - A call that the API answers with a 401 is made once more, with a new token: the API no longer takes the one that was
 *   believed good, revoked or run out by a clock that is ahead (RFC 6750, 3.1). The second answer is the answer, whatever it is.
 *   Not a call whose body is a stream, which is sent once. A 401 whose body is a stream is given back as it is, and so is the
 *   401 when no new token can be had, and one that asks for another login of the user (RFC 9470), which no new token of the same login answers.
 * - A token that the issuer bound to the key of the client, `dpop` of [OAuthClient], is sent as `Authorization: DPoP` with a
 *   proof of that key about the call (RFC 9449, 7.1), and once more with the nonce of an API that asks for one (9). The proof
 *   says the URL of the call, so the origin of the API is known: the one of the request when an engine was told it, or else
 *   [origin], or else the origin of the name that [security] gives the API,
 *   `Security.oauth2(flow).protectedResource("https://api.example.com")`. A call with such a token and no origin is an
 *   `IllegalStateException` when it is made.
 *
 * A typed WebSocket asks for one token. Register a bound token directly with a bearer, OAuth 2 or DPoP security.
 * The socket destination must match [origin] or, when omitted, the origin of the named API.
 * A bound token needs an engine that can request the proof after selecting
 * the handshake method. It uses any cached API nonce and does not retry the handshake.
 *
 * Only the calls of [security] are sent this way: another credential of the client, and a request that is made of the client
 * by hand, are not touched.
 */
fun HttpClient.with(security: Security<String, Security.Kind>, tokens: AccessTokens, origin: Origin? = null): HttpClient {
    val scheme = security.scheme
    val at = origin ?: (scheme as? OAuth2 ?: (scheme as? DPoP)?.oauth)?.resource?.let { requestOrNull(Method.GET, it)?.origin }
    return sending(security, handshake = { destination ->
        check(at == null || destination == at) { "The WebSocket destination $destination differs from the API origin $at" }
        tokens.handshake(security)
    }) { call -> tokens.send(call, if (security === scheme) at else origin) }
}
