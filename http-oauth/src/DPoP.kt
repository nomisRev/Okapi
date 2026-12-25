package http.oauth

import arrow.core.raise.recover
import http.Content
import http.DPoP
import http.HttpHandler
import http.Method
import http.OAuth2
import http.Origin
import http.QueryParameters
import http.Request
import http.Response
import http.Shown
import http.Status
import http.decodeToString
import http.requestOrNull
import http.target
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SigningKey
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The proofs of a client that has a key (RFC 9449): a token that the issuer bound to the key is of use only to who has the key,
 * so one that leaks opens nothing. A proof is a JWT of a minute's use that the key signs, about one request: its method, its
 * URL, and the access token that goes with it.
 *
 * A server may ask for a nonce of its own in the proof, `DPoP-Nonce` (8 and 9). The last one of each origin is kept and said in
 * the next proof for it, and a request that is refused for want of one is sent once more with the one that the refusal gave.
 */
internal class Proofs(val key: SigningKey, private val clock: Clock) {
    init {
        require(key.jwk != null) { "A proof is signed with a private key, whose public key goes with it: a secret proves nothing to who does not know it (RFC 9449, 4.2)." }
    }

    private val mutex = Mutex()
    private val nonces = mutableMapOf<Origin, String>()

    /** What a token that is bound to the key says of it, `cnf.jkt`, and a login as `dpop_jkt` (RFC 9449, 6.1 and 10). */
    suspend fun thumbprint(): String = key.thumbprint()

    /** The proof of one request (RFC 9449, 4.2): [url] is without its query. With [token], it is for that access token alone. */
    suspend fun proof(method: String, url: String, token: String?, nonce: String?): String {
        val claims = buildJsonObject {
            put("jti", random())
            put("htm", method)
            put("htu", url)
            put("iat", clock.now().epochSeconds)
            if (token != null) put("ath", challenge(token))
            if (nonce != null) put("nonce", nonce)
        }
        return Jwt.sign(JsonObject.serializer(), claims, key, "dpop+jwt", carryKey = true)
    }

    /**
     * Sends [request] to [origin] with its proof, and once more when the answer asks for a nonce. With [token], the request
     * carries that access token as `Authorization: DPoP` (RFC 9449, 7.1).
     */
    suspend fun send(next: HttpHandler, request: Request, origin: Origin, token: String?): Response {
        val first = next(proved(request, origin, token, mutex.withLock { nonces[origin] }))
        val nonce = first.headers["DPoP-Nonce"]?.takeIf { it.isNotEmpty() } ?: return first
        mutex.withLock { nonces[origin] = nonce }
        // A body that is a stream is sent once.
        if (!asksNonce(first) || request.body is Content.Stream || first.body is Content.Stream) return first
        val second = next(proved(request, origin, token, nonce))
        second.headers["DPoP-Nonce"]?.takeIf { it.isNotEmpty() }?.let { mutex.withLock { nonces[origin] = it } }
        return second
    }

    private suspend fun proved(request: Request, origin: Origin, token: String?, nonce: String?): Request {
        // The URL without its query and its fragment (RFC 9449, 4.2).
        val url = origin.toString() + request.copy(query = QueryParameters.Empty).target()
        var headers = request.headers.without("DPoP") + ("DPoP" to proof(request.method.name, url, token, nonce))
        if (token != null) headers = headers.without("Authorization") + ("Authorization" to "DPoP $token")
        return request.copy(headers = headers)
    }
}

// An issuer says it in the JSON of a 400, and an API in the `WWW-Authenticate` of a 401 (RFC 9449, 8 and 9).
private suspend fun asksNonce(response: Response): Boolean = when (response.status) {
    Status.Unauthorized -> response.headers.all("WWW-Authenticate").any { "use_dpop_nonce" in it }
    Status.BadRequest -> (response.body as? Content.Bytes)?.let { body ->
        try {
            ((Json.parseToJsonElement((body as Content).decodeToString()) as? JsonObject)?.get("error") as? JsonPrimitive)?.content == "use_dpop_nonce"
        } catch (_: IllegalArgumentException) {
            false
        }
    } ?: false
    else -> false
}

// ---- The API: a proof is checked against the key of its token.

/**
 * This OAuth 2 for tokens that are bound to a key of the client (RFC 9449): see [DPoP]. An endpoint is secured with it as with
 * any security, and its authentication says the key of a token: `Authentication(dpop, scopes = { … }) { token -> Bound(claims, claims.confirmation) }`.
 *
 * The proof of a request holds when all of this does (4.3):
 * - the request has one `DPoP` header, a JWT of the type `dpop+jwt` that is signed with one of [algorithms] by the public key
 *   in its header, and the thumbprint of that key is the one of the token (RFC 7638);
 * - it says the method and the URL of the request, without the query: `htm` and `htu`. The scheme, the host and the port are
 *   those of the name of the API, which is why this is of an API that has one, `protectedResource`: the `Host` of a request is
 *   what its sender wrote, and what a proxy in front of the server made of it;
 * - it says the hash of the token, `ath`;
 * - it was made no longer than [window] ago, `iat`, give or take [leeway] for a clock that is off;
 * - and it was not shown before, `jti`: [seen] remembers it. With `null`, a proof is of use for as long as it is not too old.
 *
 * No nonce is asked of a client (9).
 *
 * @param orBearer a token that is bound to no key is taken as a bearer token as well: see [DPoP].
 */
fun OAuth2.Named.dpop(
    orBearer: Boolean = false,
    seen: SeenOnce? = SeenOnce.inMemory(),
    algorithms: Set<Algorithm> = ASYMMETRIC,
    window: Duration = 60.seconds,
    leeway: Duration = 30.seconds,
    clock: Clock = Clock.System,
): DPoP {
    require(algorithms.isNotEmpty() && algorithms.all { it in ASYMMETRIC }) { "A proof is signed with a private key (RFC 9449, 4.2), and these are $algorithms." }
    return DPoP(this, orBearer, algorithms.map { it.name }) { shown -> proves(shown, seen, algorithms, window, leeway, clock) }
}

/** Every algorithm of a key pair: a proof is of none other (RFC 9449, 4.3). */
private val ASYMMETRIC: Set<Algorithm> = Algorithm.entries.filterNot { it.name.startsWith("HS") }.toSet()

private suspend fun proves(shown: Shown, seen: SeenOnce?, algorithms: Set<Algorithm>, window: Duration, leeway: Duration, clock: Clock): Boolean {
    // One proof, and not two to choose from (RFC 9449, 4.3, 1).
    val proof = shown.proofs.singleOrNull() ?: return false
    // Its type, its algorithm, its key and its signature (2 to 7), and `iat` not after now.
    val read = recover<JwtProblem, _>({ Jwt.selfSigned(JsonObject.serializer(), proof, "dpop+jwt", algorithms, leeway, clock) }) { return false }
    fun said(name: String): String? = (read.claims[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
    // The key of the token (7.1), and the token itself (4.3, 12).
    if (read.thumbprint != shown.thumbprint || said("ath") != challenge(shown.token)) return false
    // This request (8 and 9): the method as it is written, and the URL without its query and its fragment, compared as URLs
    // are: the case of the host, the port of the scheme and the escapes of the path make no difference (RFC 3986, 6.2).
    if (said("htm") != shown.method.name) return false
    val url = said("htu")?.substringBefore('#')?.let { requestOrNull(Method.GET, it) } ?: return false
    if (shown.origin == null || url.origin != shown.origin || url.path != shown.path) return false
    // Made now (11).
    val made = (read.claims["iat"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.let { Instant.fromEpochMilliseconds((it * 1000).toLong()) } ?: return false
    val now = clock.now()
    if (made < now - window - leeway) return false
    // And not shown before (11.1). Asked last, so that only a proof that holds is remembered.
    val id = said("jti")?.takeIf { it.isNotEmpty() } ?: return false
    return seen == null || seen.firstOf("dpop ${read.thumbprint}", id, now, made + window + leeway + leeway)
}
