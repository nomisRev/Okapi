package http.oauth

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.Content
import http.DPoP
import http.HttpClient
import http.HttpHandler
import http.Method
import http.Middleware
import http.OAuth2
import http.Origin
import http.Request
import http.Security
import http.Status
import http.StepUp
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

    // The access tokens that these gave last, with their type: a call that was sent with one of them may still be on its way
    // or be answered, while others renewed. Only they are these tokens' to prove and to replace. A token that is not among
    // them is of another credential of the client, or older than any call: it goes as it was written.
    private val recent = LinkedHashMap<String, Tokens>().also { all -> first?.let { all[it.accessToken] = it } }

    private fun remember(tokens: Tokens) {
        recent.remove(tokens.accessToken)
        recent[tokens.accessToken] = tokens
        if (recent.size > RECENT) recent.remove(recent.keys.first())
    }

    /** Whether [token] is an access token that these gave, among the last few. */
    internal suspend fun gave(token: String): Boolean = mutex.withLock { token in recent }

    /**
     * How [token] is sent when the security of the API wrote it as [scheme]: with the proofs of the key that the issuer bound
     * it to (RFC 9449, 5 and 7.1), or `null` for a token that goes as it was written. That is a token that is bound to no key,
     * and one that these did not give: its proof, when it has one, is of the key of who gave it.
     */
    internal suspend fun proves(scheme: String, token: String): Proofs? {
        val type = mutex.withLock { recent[token]?.tokenType } ?: return null
        if (proofs != null && type.equals("DPoP", ignoreCase = true)) return proofs
        // An API of bound tokens alone takes no other (7.1), and the issuer gave this client one: nothing that is sent would be taken.
        check(scheme != "DPoP") { "The issuer gave a token of the type $type, which is bound to no key, and this API takes only tokens that are (RFC 9449, 7.1): give the client a key, `dpop`, or ask the issuer why it binds nothing." }
        return null
    }

    // An issuer that does not say how long a token lives is taken at its word: the token is used until an API refuses it (RFC 6749, 5.1), and then [forget].
    // The margin is at most half of the life of a token, or one of a minute would be asked for at every call.
    private fun keep(tokens: Tokens, obtained: Instant): Kept =
        Kept(tokens, tokens.expiresIn?.let { obtained + it.seconds - minOf(margin, it.seconds / 2) })

    private fun Kept.fresh(): Boolean = until == null || clock.now() < until

    /** The access token, renewed first when it has run out. */
    context(raise: Raise<OAuthProblem>)
    suspend fun token(): String {
        published?.takeIf { it.fresh() }?.let { return it.tokens.accessToken }
        return mutex.withLock {
            // Another caller renewed it while this one waited.
            kept?.takeIf { it.fresh() }?.let { return it.tokens.accessToken }
            withContext(NonCancellable) {
                val asked = clock.now()
                val before = kept?.tokens
                val answer = renew(before)
                // An issuer that sends no new refresh token leaves the old one in use (RFC 6749, 6).
                val tokens = if (answer.refreshToken == null && before?.refreshToken != null) answer.copy(refreshToken = before.refreshToken) else answer
                // Kept first: when `renewed` throws, this call fails, and the next one still has the new refresh token.
                remember(tokens)
                kept = keep(tokens, asked)
                try {
                    renewed(tokens)
                } finally {
                    published = kept
                }
                tokens.accessToken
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
}

/**
 * The access token ran out, and nothing renews it: the issuer gave no refresh token. The user logs in again.
 * A refresh token that the issuer no longer takes is the [OAuthError] `invalid_grant` that it answers, and means the same.
 */
data object LoginOver : OAuthProblem

/** Tokens are renewed this long before the issuer's time is over, for the clock of the API and the time that a call takes. */
internal val MARGIN: Duration = 60.seconds

// A call is not on its way for longer than a handful of renewals take.
private const val RECENT = 8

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
 * This client with the token of [tokens] as the credential of [security], and with [renewedOnce] around it:
 * `nettyClient("https://api.example.com").with(oauth, tokens)`.
 *
 * It is `with(tokens.renewedOnce()).with(security) { tokens.tokenOrThrow() }`: a call fails with an [OAuthException] when no token can
 * be had. Where a call has a `Raise<OAuthProblem>` of its own, the credential can raise there instead:
 * `client.with(oauth) { tokens.token() }`, for calls that are made inside that `Raise`.
 *
 * [origin] is where the API is, for the tokens of a client with a key: see [renewedOnce]. Without it, it is the origin of the
 * name that [security] gives the API, `Security.oauth2(flow).protectedResource("https://api.example.com")`.
 */
fun HttpClient.with(security: Security<String, Security.Kind>, tokens: AccessTokens, origin: Origin? = null): HttpClient =
    with(tokens.renewedOnce(origin ?: (security as? OAuth2 ?: (security as? DPoP)?.oauth)?.resource?.let { requestOrNull(Method.GET, it)?.origin })).with(security) { tokens.tokenOrThrow() }

/**
 * A call that an API answers with a 401 is made once more, with a new token: the API no longer takes the one that was believed good,
 * revoked or run out by a clock that is ahead (RFC 6750, 3.1). The second answer is the answer, whatever it is.
 *
 * Only a request that carried a token of these as `Authorization: Bearer` or `DPoP`, and whose body is not a stream, which is sent once.
 * A 401 whose body is a stream is given back as it is, and so is the 401 when no new token can be had: the call is answered
 * what the API said. So is a 401 that asks for another login of the user (RFC 9470), which no new token of the same login answers.
 *
 * A token that the issuer bound to the key of the client, `dpop` of [OAuthClient], is sent as `Authorization: DPoP` with a
 * proof of that key about the call (RFC 9449, 7.1), and once more with the nonce of an API that asks for one (9). The proof
 * says the URL of the call, so the origin of the API is known: the one of the request when an engine was told it, or else
 * [origin]. A call with such a token and no origin is an `IllegalStateException` when it is made.
 */
fun AccessTokens.renewedOnce(origin: Origin? = null): Middleware = { handler ->
    val next: HttpHandler = { request ->
        val [scheme, token] = credential(request)
        // A security of bound tokens says the token as `DPoP` itself, and one that takes both says `Bearer`, also for a token
        // that these tokens know to be bound. A token of another credential of the client is not touched: its proof is its own.
        val proofs = token?.let { proves(scheme, it) }
        if (proofs == null || token == null) {
            handler(request)
        } else {
            val at = request.origin ?: origin
                ?: error("A token that is bound to a key is sent with a proof that says the URL of the call (RFC 9449, 4.2): say the origin of the API, `with(oauth, tokens, Origin(\"https://api.example.com\"))`.")
            proofs.send(handler, request, at, token)
        }
    }
    { request ->
        val response = next(request)
        val [scheme, sent] = credential(request)
        // A token of another credential is not these tokens' to replace: theirs would go to a call that it was not meant for.
        if (response.status != Status.Unauthorized || sent == null || request.body is Content.Stream || response.body is Content.Stream || !gave(sent)) {
            response
        } else if (StepUp.asked(response.headers) != null) {
            // The token is good, and its login is not: a renewed token has the same login behind it (RFC 9068, 2.2.1), so only the user can answer this.
            response
        } else {
            // Another call may have renewed it already: then that token is tried, and the issuer is not asked again.
            forget(sent)
            val token = recover<OAuthProblem, String?>({ token() }) { null }
            if (token == null) response else next(request.copy(headers = request.headers.without("Authorization") + ("Authorization" to "$scheme $token")))
        }
    }
}

// The scheme and the token of a request that has one as `Bearer` or as `DPoP`.
private fun credential(request: Request): Pair<String, String?> {
    val said = request.headers["Authorization"] ?: return "Bearer" to null
    return when {
        said.startsWith("Bearer ", ignoreCase = true) -> "Bearer" to said.substring(7)
        said.startsWith("DPoP ", ignoreCase = true) -> "DPoP" to said.substring(5)
        else -> "Bearer" to null
    }
}
