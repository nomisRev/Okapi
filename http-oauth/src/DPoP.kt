package http.oauth

import http.Content
import http.HttpHandler
import http.Origin
import http.QueryParameters
import http.Request
import http.Response
import http.Status
import http.decodeToString
import http.target
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.SigningKey
import kotlin.time.Clock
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
