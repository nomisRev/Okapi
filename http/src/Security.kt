package http

import kotlin.jvm.JvmInline
import arrow.core.raise.Raise
import kotlin.io.encoding.Base64
import kotlin.jvm.JvmName
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

// Security is the one place where the two sides of an endpoint differ:
// the client sends a credential, and the server turns it into a principal before it reads the input.

/**
 * How a request says who sends it. [C] is what a client gives and what a server verifies: the credential of a scheme,
 * and what was added to it with `with`. [K] is what the compiler knows of it: see [Kind].
 *
 * A security is a value, like a path: it is declared once, and every endpoint that it secures uses it.
 * `val xero = oauth.with(Header.string("Xero-Tenant-Id"))` is a security that reads a token and a tenant.
 */
sealed class Security<C, out K : Security.Kind> {
    /**
     * What the compiler knows of a security. No code says it: [bearer] makes a [Required] one and [oauth2] a [RequiredScoped] one,
     * and [optional] makes an [Optional] and an [OptionalScoped] one of them. `with` and [transform] keep it.
     */
    sealed interface Kind

    /** A credential must be there: a request without one is answered before anything is verified. */
    sealed interface Required : Kind

    /** A credential may be there: nobody is refused for not having one. */
    sealed interface Optional : Kind

    /** OAuth 2 is in it: an endpoint can ask a token for scopes. */
    sealed interface Scoped : Kind

    // Neither is a `Required` or an `Optional`: then the verification of a security without scopes, which does not take
    // them, would take OAuth 2 as well, and the scopes of an endpoint would go nowhere. The authentication of OAuth 2 says
    // the scopes of its principal, and the route compares them: `Authentication(oauth, granted = { it.scopes }) { token -> … }`.

    /** OAuth 2, and a credential must be there. */
    sealed interface RequiredScoped : Scoped

    /** OAuth 2, and a credential may be there. */
    sealed interface OptionalScoped : Scoped

    // Not a `RequiredScoped`: then the verification of OAuth 2, which says no key of a token, would take it, and no proof would be asked.

    /** OAuth 2 whose tokens are bound to a key: its authentication says the key of a token, and a credential must be there. See [DPoP]. */
    sealed interface RequiredBound : Scoped

    /** The scheme that this security is made of. A scheme is its own. */
    abstract val scheme: Security<*, *>

    /** What it reads of a request: the scheme first, and then each part in the order in which it was added. */
    internal abstract val docs: List<Doc>

    /** Extra inputs alongside the credential, in declaration order. */
    val parameters: List<Doc> get() = docs.drop(scheme.docs.size)

    /** Whether a missing credential is refused before verification. */
    val required: Boolean get() = docs.first().required

    val hasChallenge: Boolean get() = challenge != null

    /**
     * What a request has for this security, or [NoCredential] when a credential that must be there is not.
     * A credential that is there and cannot be read is a [Rejected], as a part that cannot be read is: a request that
     * cannot be read (RFC 9110, 15.5.1), whether the credential must be there or not.
     */
    internal abstract fun read(message: Incoming): Any?

    internal abstract fun write(credential: C, message: Outgoing)

    /** What a 401 says in `WWW-Authenticate`, when the scheme has a name there. */
    internal abstract val challenge: String?

    /** The answer to a request that this scheme does not take, whatever its credential is, or `null`: a cookie that another site made the browser send. */
    internal open fun refusal(request: Request): Response? = null

    /**
     * What a call sends for this security when its client was given no credential for it: see [HttpClient.with].
     * `null` when there is nothing that it can send, and the call is refused.
     */
    internal open fun whenNotGiven(http: HttpClient): (suspend (Call<C>) -> Response)? = null

    internal open fun handshake(http: HttpClient): suspend () -> WebSocketCredential<C> =
        http.handshake(this) ?: error("No WebSocket credential for $this. Use client.with(security) { … }.")

    /**
     * What this security reads, as another type: `oauth.with(tenant).transform({ [token, tenant] -> XeroCall(token, tenant) }, { it.token to it.tenant })`.
     * A client gives a security and a server reads it, so it takes both directions, as [Part.transform] does.
     *
     * [to] may throw [IllegalArgumentException] to refuse a value, and the request is then one that cannot be read.
     */
    fun <B> transform(to: (C) -> B, from: (B) -> C): Security<B, K> = Transformed(this, to, from)

    companion object {
        /** `Authorization: Bearer <token>`. What a token is, is for the server to say: a session, a JWT. */
        fun bearer(): Security<String, Required> = Bearer

        /** `Authorization: Basic <user:password in base64>`. A 401 names the [realm]. */
        fun basic(realm: String = "api"): Security<BasicCredentials, Required> = Basic(realm)

        /**
         * A key in a header, in the query or in a cookie: `Security.apiKey(Header.string("X-Api-Key"))`.
         *
         * A cookie is what a browser sends by itself, also for the page of another site. So an endpoint whose key is a cookie
         * refuses, with 403, a request that is not safe and that a page of another origin made the browser send: the rules of
         * [crossOriginProtection], which nobody has to add. [trusted] are the origins whose pages may: the application's own
         * front end on another origin. A key in a header has no such rule, and takes no [trusted]: a page cannot make a browser write it.
         */
        fun <C> apiKey(key: Parameter<C, InRequest>, trusted: Set<Origin> = []): Security<C, Required> = ApiKey(key, trusted)

        /** OAuth 2. On the wire it is a bearer token, and the flows say where a client gets one. */
        fun oauth2(flow: OAuthFlow, vararg flows: OAuthFlow): OAuth2 = OAuth2([flow] + flows)
    }
}

/**
 * What [Security.read] returns for a request without a credential that must be there. Null is a credential that may be missing.
 * A security that needs a credential answers it with a 401 (RFC 9110, 15.5.2), and an optional one reads it as nobody.
 */
internal object NoCredential

private const val AUTHORIZATION = "Authorization"

private fun unreadable(reason: String): Nothing = throw Rejected([Problem(In.Header, AUTHORIZATION, false, reason)])

/**
 * The credential of the one `Authorization` header when it is of [scheme], or [NoCredential] when there is none of [scheme].
 * It is unreadable when it is empty, or when there are two headers: which of the two would it be?
 */
private fun Incoming.authorization(scheme: String): Any {
    val values = headers.all(AUTHORIZATION)
    if (values.isEmpty()) return NoCredential
    if (values.size > 1) unreadable("has ${values.size} values, and one is expected")
    val value = values[0].trim()
    // `Bearer`, alone, is a bearer credential that is empty. `Bearerish x` is of another scheme.
    if (!value.startsWith(scheme, ignoreCase = true) || (value.length > scheme.length && value[scheme.length] != ' ')) return NoCredential
    val credential = value.substring(scheme.length).trim()
    if (credential.isEmpty()) unreadable("has no credential after $scheme")
    return credential
}

data object Bearer : Security<String, Security.Required>() {
    override val scheme: Security<*, *> get() = this
    override val docs: List<Doc> get() = [Doc(In.Header, AUTHORIZATION, "bearer token", true)]
    override val challenge: String get() = "Bearer"

    // A token is token68 (RFC 6750, 2.1): `Bearer a b c` carries no token, and not the token `a b c`.
    override fun read(message: Incoming): Any {
        val token = message.authorization("Bearer")
        return if (token !is String || token68(token)) token else unreadable("is not a bearer token")
    }

    override fun write(credential: String, message: Outgoing) {
        require(token68(credential)) { "A bearer token is letters, digits and -._~+/, then = for padding (RFC 6750, 2.1)." }
        message.headers.add(AUTHORIZATION, "Bearer $credential")
    }

    /** `1*( ALPHA / DIGIT / "-" / "." / "_" / "~" / "+" / "/" ) *"="` */
    internal fun token68(text: String): Boolean {
        var end = text.length
        while (end > 0 && text[end - 1] == '=') end--
        if (end == 0) return false
        for (index in 0 until end) {
            val c = text[index]
            if (!(c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~+/")) return false
        }
        return true
    }

    override fun toString(): String = "bearer"
}

/** A user and a password, as [Security.basic] carries them. Its text does not show the password. */
data class BasicCredentials(val user: String, val password: String) {
    init {
        require(':' !in user) { "A user name cannot contain ':': on the wire it ends at the first one." }
    }

    override fun toString(): String = "BasicCredentials(user=$user, password=***)"
}

data class Basic(val realm: String) : Security<BasicCredentials, Security.Required>() {
    override val scheme: Security<*, *> get() = this
    override val docs: List<Doc> get() = [Doc(In.Header, AUTHORIZATION, "basic credentials", true)]
    override val challenge: String get() = "Basic realm=\"${realm.replace("\\", "\\\\").replace("\"", "\\\"")}\", charset=\"UTF-8\""

    override fun read(message: Incoming): Any {
        val encoded = message.authorization("Basic")
        if (encoded !is String) return encoded
        // Bytes that are not UTF-8 are read as U+FFFD, and the application verifies what it gets (issue 19).
        val text = try {
            base64.decode(encoded).decodeToString()
        } catch (_: IllegalArgumentException) {
            return unreadable("is not basic credentials in base64")
        }
        val colon = text.indexOf(':')
        return if (colon < 0) unreadable("is not basic credentials: no ':'") else BasicCredentials(text.substring(0, colon), text.substring(colon + 1))
    }

    override fun write(credential: BasicCredentials, message: Outgoing) {
        message.headers.add(AUTHORIZATION, "Basic " + base64.encode("${credential.user}:${credential.password}".encodeToByteArray()))
    }

    override fun toString(): String = "basic"

    private companion object {
        val base64 = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
    }
}

class ApiKey<C> internal constructor(val key: Parameter<C, InRequest>, private val trusted: Set<Origin> = []) : Security<C, Security.Required>() {
    override val scheme: Security<*, *> get() = this
    override val docs: List<Doc> get() = key.docs
    override val challenge: String? get() = null
    private val place: String = key.docs.single().label
    private val cookie: Boolean = key.docs.single().location == In.Cookie

    init {
        require(cookie || trusted.isEmpty()) { "Only a key in a cookie is sent by a browser itself, and has origins to trust: $place is none." }
    }

    // Protection against cross-site request forgery where the credential is: no endpoint with a cookie is without it.
    override fun refusal(request: Request): Response? =
        if (cookie && crossSite(request) && !trusted(request, trusted)) refused(request) else null

    // The name of a header is the same name in any case.
    private val same: String = if (key.docs.single().location == In.Header) Headers.key(place) else place

    override fun read(message: Incoming): Any? = try {
        key.read(message)
    } catch (e: Rejected) {
        if (e.problems.all { it.missing }) NoCredential else throw e
    }

    override fun write(credential: C, message: Outgoing) = key.write(credential, message)

    override fun equals(other: Any?): Boolean = other is ApiKey<*> && other.same == same

    override fun hashCode(): Int = same.hashCode()

    override fun toString(): String = "apiKey in $place"
}

/** OAuth 2, as [Security.oauth2] makes it. An endpoint can ask a token for scopes: `.secured(oauth, "users:write")`. */
open class OAuth2 internal constructor(val flows: List<OAuthFlow>, resource: String? = null) : Security<String, Security.RequiredScoped>() {
    /** The name of the API, when [protectedResource] said one. */
    open val resource: String? = resource

    override val scheme: Security<*, *> get() = this
    override val docs: List<Doc> get() = Bearer.docs

    // A 401 says where the metadata of the resource is, so that a client finds the issuer to ask for a token (RFC 9728, 5.1).
    override val challenge: String get() = resource.let { if (it == null) Bearer.challenge else "Bearer resource_metadata=\"${resourceMetadataUrl(it)}\"" }

    /**
     * This security for the API that is named [resource], `https://api.example.com` or `https://example.com/billing`: a 401 of
     * its endpoints says where the metadata of the API is, `resource_metadata` in `WWW-Authenticate` (RFC 9728, 5.1), and a
     * client that knows nothing of the API reads there which issuer gives its tokens. `http-oauth` serves that document:
     * `protectedResource`.
     *
     * What needs to know where the API is asks for the [Named] that this returns: the check of a proof (RFC 9449, 4.3) compares
     * the URL that the client signed with this name, and not with the `Host` that a request says of itself.
     *
     * The name is a URL of https (RFC 9728, 1.2). One of http is taken on this machine, and on a host of [plainHttp]: an API
     * that others reach by a name without TLS, as in a compose file. Tokens that go there can be read on the way.
     */
    fun protectedResource(resource: String, plainHttp: PlainHttpHosts = []): Named {
        // A resource is named by a URL of https without a fragment (RFC 9728, 1.2), and it is written in a quoted string here.
        // `http` is for a server on this machine, where a test and a developer run one, and for a host of [plainHttp].
        val url = if ("://" in resource && resource.none { it == '#' || it == '"' || it == '\\' || it <= ' ' }) requestOrNull(Method.GET, resource) else null
        require(url != null && (url.origin?.scheme == Scheme.Https || url.origin?.host?.let { it in plainHttp } == true)) {
            "A protected resource is named by a URL of https without a fragment (RFC 9728, 1.2), or of http on this machine or a host of plainHttp, and this is `$resource`."
        }
        return Named(flows, resource)
    }

    override fun read(message: Incoming): Any = Bearer.read(message)

    override fun write(credential: String, message: Outgoing) = Bearer.write(credential, message)

    override fun equals(other: Any?): Boolean = other is OAuth2 && other.flows == flows && other.resource == resource

    override fun hashCode(): Int = 31 * flows.hashCode() + resource.hashCode()

    override fun toString(): String = "oauth2"

    /** OAuth 2 for an API whose name is known: see [protectedResource]. */
    class Named internal constructor(flows: List<OAuthFlow>, override val resource: String) : OAuth2(flows, resource)
}

/**
 * OAuth 2 whose tokens are bound to a key of the client (RFC 9449): a request says its token as `Authorization: DPoP`, and
 * shows a proof of the key in the `DPoP` header, a JWT about this one request. A token that leaks is then of no use to who
 * has it. `http-oauth` makes one, with the check of a proof: `oauth.protectedResource("https://api.example.com").dpop()`.
 *
 * The API has a name, [OAuth2.Named]: a proof is about a URL (4.3), and the name is where the clients of the API send. The
 * `Host` of a request is what its sender wrote, and a proof that was made for another API would pass an API that believed it.
 *
 * Its authentication says the key that a token is bound to, [Bound], and the route of every endpoint checks the proof against
 * it before the handler runs: `Authentication(dpop, scopes = { it.scopes }) { token -> Bound(claims, claims.confirmation) }`.
 * A proof that does not hold is answered with a 401 and `WWW-Authenticate: DPoP error="invalid_dpop_proof"` (7.1).
 *
 * With [orBearer], a token that is bound to no key is taken as `Authorization: Bearer` as well, for clients that have no key
 * yet. A token that is bound to a key is refused as a bearer token: it would be of use to who stole it (7.2).
 *
 * A client writes the token as `Authorization: DPoP`, and the `AccessTokens` of `http-oauth` add the proof. A client of its own
 * making adds it with `OAuthClient.proving`; a call without one is refused by the API, for the proof.
 *
 * @param algorithms the algorithms of a proof that [proves] takes, as a 401 names them in `algs` (7.1).
 * @param proves checks a proof and may request a fresh proof with a server nonce (9).
 */
class DPoP(val oauth: OAuth2.Named, val orBearer: Boolean, val algorithms: List<String>, internal val proves: suspend (Shown) -> Proof) : Security<String, Security.RequiredBound>() {
    /** Only an otherwise valid proof can be challenged for a nonce (RFC 9449, 9). */
    sealed interface Proof {
        data object Invalid : Proof
        class UseNonce(val nonce: String) : Proof {
            init { require(validNonce(nonce)) { "Invalid DPoP nonce" } }
        }
        class Valid(val nextNonce: String? = null) : Proof {
            init { require(nextNonce == null || validNonce(nextNonce)) { "Invalid DPoP nonce" } }
        }
    }

    companion object {
        /** A single opaque nonce of 1*NQCHAR (RFC 9449, 8.1 and RFC 6749, Appendix A). */
        fun validNonce(value: String): Boolean =
            value.isNotEmpty() && value.all { it == '!' || it in '#'..'[' || it in ']'..'~' }
    }

    init {
        require(algorithms.isNotEmpty() && algorithms.all { name -> name.isNotEmpty() && name.all { it.isLetterOrDigit() || it in "-_+." } }) {
            "The algorithms of a proof are names of JWS algorithms, like ES256, and these are $algorithms."
        }
    }

    override val scheme: Security<*, *> get() = this
    override val docs: List<Doc> get() = Bearer.docs

    // `algs` says what a proof is signed with, and the metadata of the resource is said as for a bearer token (RFC 9449, 7.1; RFC 9728, 5.1).
    internal val bound: String =
        "DPoP algs=\"${algorithms.joinToString(" ")}\", resource_metadata=\"${resourceMetadataUrl(oauth.resource)}\""

    // A server that takes both says both (RFC 9449, 7.2).
    override val challenge: String get() = if (orBearer) "${oauth.challenge}, $bound" else bound

    override fun read(message: Incoming): Any {
        val token = message.authorization("DPoP")
        if (token is String) return if (Bearer.token68(token)) token else unreadable("is not a token")
        // `Bearer` is another scheme to a server that takes bound tokens alone: a request without a credential.
        return if (orBearer) Bearer.read(message) else NoCredential
    }

    // A token of this security is said as what the API takes. To an API of bound tokens alone that is `DPoP`, so a call
    // that nothing gave a proof is refused for the proof, and is never a bearer token on its way (RFC 9449, 7.1). To an API
    // that takes both it is `Bearer`, and what knows that the token is bound says it as `DPoP`, with the proof.
    override fun write(credential: String, message: Outgoing) {
        if (orBearer) return Bearer.write(credential, message)
        require(Bearer.token68(credential)) { "A token is letters, digits and -._~+/, then = for padding (RFC 6750, 2.1)." }
        message.headers.add("Authorization", "DPoP $credential")
    }

    override fun toString(): String = "oauth2 with DPoP"
}

/**
 * The principal of a token, and the key that the token is bound to: [thumbprint] is the `cnf.jkt` of the token, as its claims
 * or its introspection say it (RFC 9449, 6.1 and 6.2), and `null` for a token that is bound to no key.
 */
class Bound<out P>(val principal: P, val thumbprint: String?)

/**
 * What a request shows for a token that is bound to a key (RFC 9449, 4.3 and 7.1): every `DPoP` header that it has, where it
 * was sent, and the token with the thumbprint of its key. [origin] is the one of the name of the API when the security has
 * one, `protectedResource`, and else where the engine says that the request was sent.
 */
class Shown(val proofs: List<String>, val method: Method, val origin: Origin?, val path: List<String>, val token: String, val thumbprint: String)

/**
 * Where the metadata of the API that is named [resource] is: `/.well-known/oauth-protected-resource` between the host and the
 * path of its name (RFC 9728, 3.1). `https://example.com/billing` has it at `https://example.com/.well-known/oauth-protected-resource/billing`.
 */
fun resourceMetadataUrl(resource: String): String {
    val start = resource.indexOf("://") + 3
    val mark = resource.indexOfFirst(start) { it == '/' || it == '?' }
    val host = if (mark < 0) resource else resource.substring(0, mark)
    // The name of a host alone, with or without the slash, has no path to put after it.
    val rest = if (mark < 0) "" else resource.substring(mark).let { if (it == "/") "" else it }
    return "$host/.well-known/oauth-protected-resource$rest"
}

private val LOOPBACK: Set<String> = ["localhost", "127.0.0.1", "[::1]", "::1"]

/**
 * The hosts that an issuer, its endpoints and an API may be on without TLS: `plainHttp = ["keycloak", "api"]`, for what a developer
 * or a test reaches by a name, as in a compose file. This machine, `localhost`, `127.0.0.1` and `[::1]`, is always one.
 *
 * Every other URL is of `https` (RFC 8414, 2; RFC 6749, 3.1 and 3.2), because the secret of the client, the codes and the tokens go there.
 * It is a list of hosts, and no switch, so that it cannot cover the issuer of production: that one is not in it.
 * A host is a name or an address as the URL has it, without a port.
 */
@JvmInline
value class PlainHttpHosts private constructor(private val hosts: Set<String>) {
    operator fun contains(host: String): Boolean = host.lowercase().let { it in LOOPBACK || it in hosts }

    override fun toString(): String = "PlainHttpHosts(${hosts.joinToString()})"

    companion {
        /** For a literal: `plainHttp = ["keycloak", "id.test"]`. */
        operator fun of(vararg hosts: String): PlainHttpHosts {
            require(hosts.all { host -> host.isNotEmpty() && host.none { it in ":/?#@ " } }) { "A host is a name or an address without a scheme, a port or a path: ${hosts.toList()}." }
            return PlainHttpHosts(hosts.mapTo(LinkedHashSet()) { it.lowercase() })
        }
    }
}

private inline fun String.indexOfFirst(from: Int, predicate: (Char) -> Boolean): Int {
    for (index in from until length) if (predicate(this[index])) return index
    return -1
}

/** Where a client gets a token, as OAuth 2 names the ways: [authorizationCode], [clientCredentials]. */
class OAuthFlow internal constructor(val name: String, val authorizationUrl: String?, val tokenUrl: String) {
    override fun equals(other: Any?): Boolean =
        other is OAuthFlow && other.name == name && other.authorizationUrl == authorizationUrl && other.tokenUrl == tokenUrl

    override fun hashCode(): Int = 31 * (31 * name.hashCode() + authorizationUrl.hashCode()) + tokenUrl.hashCode()

    override fun toString(): String = name
}

/** A user logs in at [authorizationUrl], and the client changes the code that it gets for a token at [tokenUrl]. */
fun authorizationCode(authorizationUrl: String, tokenUrl: String): OAuthFlow = OAuthFlow("authorizationCode", authorizationUrl, tokenUrl)

/** No user: the client gets a token for itself at [tokenUrl]. */
fun clientCredentials(tokenUrl: String): OAuthFlow = OAuthFlow("clientCredentials", null, tokenUrl)

// ---- What a security is made of besides its scheme. Each is equal to another that reads the same of a request,
// so a security that is written twice is one security, as a scheme is.

// Where a part is, as two securities compare it. The name of a header is the same name in any case.
private fun List<Doc>.places(): List<String> = map {
    (if (it.location == In.Header) Headers.key(it.label) else it.label) + ": ${it.type}" + if (it.required) "" else "?"
}

private class With<A, B, C, K : Security.Kind>(
    val security: Security<A, K>,
    val part: Part<B, InRequest>,
    val build: (A, B) -> C,
    val first: (C) -> A,
    val second: (C) -> B,
) : Security<C, K>() {
    override val scheme: Security<*, *> get() = security.scheme
    override val docs: List<Doc> = security.docs + part.docs
    override val challenge: String? get() = security.challenge
    private val places: List<String> = part.docs.places()

    init {
        // What the compiler cannot see is checked here, once, when the value is created.
        for (doc in part.docs) {
            check(doc.location != In.Body) {
                "$security: a security takes a header or a query parameter, and this part is a body. The body of a request is the input of its endpoint."
            }
            check(doc.location != In.Path) {
                "$security: a security takes a header or a query parameter, and this part is the capture '${doc.name}' of a path. A capture is the input of the endpoint with that path."
            }
        }
        docs.requireDistinct("The security '$this'")
    }

    override fun read(message: Incoming): Any? {
        var problems: List<Problem> = []
        val credential = try {
            security.read(message)
        } catch (e: Rejected) {
            problems = e.problems
            null
        }
        // A caller without a credential is told that, and not what else its request lacks.
        if (credential === NoCredential) return NoCredential
        val value = try {
            part.read(message)
        } catch (e: Rejected) {
            problems = problems + e.problems
            null
        }
        // Everything that cannot be read is told at once, as for an input.
        if (problems.isNotEmpty()) throw Rejected(problems)
        @Suppress("UNCHECKED_CAST")
        return build(credential as A, value as B)
    }

    override fun write(credential: C, message: Outgoing) {
        security.write(first(credential), message)
        part.write(second(credential), message)
    }

    override fun equals(other: Any?): Boolean = other is With<*, *, *, *> && other.security == security && other.places == places

    override fun hashCode(): Int = 31 * security.hashCode() + places.hashCode()

    override fun toString(): String = "$security with ${part.docs.joinToString(" and ") { it.label }}"
}

/** One part more. [build] makes what the security reads of what was there and the part, and [first] and [second] take that apart again. */
internal fun <A, B, C, K : Security.Kind> Security<A, K>.withPart(
    part: Part<B, InRequest>,
    build: (A, B) -> C,
    first: (C) -> A,
    second: (C) -> B,
): Security<C, K> = With(this, part, build, first, second)

private class Maybe<C : Any, K : Security.Kind>(val security: Security<C, *>) : Security<C?, K>() {
    override val scheme: Security<*, *> get() = security.scheme
    override val docs: List<Doc> = security.docs.notRequired()
    override val challenge: String? get() = security.challenge

    override fun read(message: Incoming): Any? {
        val credential = security.read(message)
        return if (credential === NoCredential) null else credential
    }

    override fun write(credential: C?, message: Outgoing) {
        if (credential != null) security.write(credential, message)
    }

    // It may be missing: a client that was given the credential of [security] sends that one, and any other client sends none.
    override fun whenNotGiven(http: HttpClient): suspend (Call<C?>) -> Response = http.sender(security) ?: { it.send(null) }

    override fun handshake(http: HttpClient): suspend () -> WebSocketCredential<C?> =
        http.handshake(this) ?: http.handshake(security) ?: { WebSocketCredential(null) }

    override fun equals(other: Any?): Boolean = other is Maybe<*, *> && other.security == security

    override fun hashCode(): Int = security.hashCode() + 1

    override fun toString(): String = if (security is With<*, *, *, *>) "optional ($security)" else "optional $security"
}

/**
 * This security when its credential may be missing. It reads null then, and nobody is refused for not having one.
 *
 * `oauth.optional().with(tenant)` reads a `Pair<String?, String>`: anybody, for a tenant that must be there.
 * `oauth.with(tenant).optional()` reads a `Pair<String, String>?`: a token and its tenant, or nobody.
 */
fun <C : Any> Security<C, Security.Required>.optional(): Security<C?, Security.Optional> = Maybe(this)

@JvmName("optionalScoped")
fun <C : Any> Security<C, Security.RequiredScoped>.optional(): Security<C?, Security.OptionalScoped> = Maybe(this)

// It is equal to another one of the same security, whatever the two functions are: on the wire they are the same,
// and the compiler has told their types apart before anything compares them.
private class Transformed<A, B, K : Security.Kind>(val security: Security<A, K>, val to: (A) -> B, val from: (B) -> A) : Security<B, K>() {
    override val scheme: Security<*, *> get() = security.scheme
    override val docs: List<Doc> get() = security.docs
    override val challenge: String? get() = security.challenge

    override fun read(message: Incoming): Any? {
        val value = security.read(message)
        if (value === NoCredential) return NoCredential
        return try {
            @Suppress("UNCHECKED_CAST")
            to(value as A)
        } catch (e: IllegalArgumentException) {
            throw Rejected(docs.map { Problem(it.location, it.name, false, e.message ?: "invalid") })
        }
    }

    override fun write(credential: B, message: Outgoing) = security.write(from(credential), message)

    override fun equals(other: Any?): Boolean = other is Transformed<*, *, *> && other.security == security

    override fun hashCode(): Int = security.hashCode() + 2

    override fun toString(): String = security.toString()
}

/**
 * An [endpoint] that asks who calls it: the client gives what the [security] reads, a [C],
 * and the server turns it into a principal before it reads the input.
 */
class Secured<C, I, E, O> internal constructor(
    override val security: Security<C, Security.Kind>,
    /** The scopes that a token needs here. Only a security with OAuth 2 in it has them. */
    override val scopes: Set<String>,
    val endpoint: Endpoint<I, E, O>,
    /** The login that a token needs here, when the endpoint asks for more than the rest of the API does. */
    override val stepUp: StepUp? = null,
) : SecuredOperation<C> {
    override val method: Method get() = endpoint.method
    override val path: Path<*> get() = endpoint.path
    override val documentation: Documentation get() = endpoint.documentation

    init {
        (security.docs + endpoint.input.docs).requireDistinct("$endpoint: the security and the input together: the request")
    }

    /** The request a client sends for [input] with [credential]. */
    fun encode(input: I, credential: C): Request {
        val message = Outgoing()
        endpoint.input.write(input, message)
        security.write(credential, message)
        return endpoint.request(message)
    }

    override fun describe(): String {
        val lines = endpoint.describe().lines()
        val asked = if (scopes.isEmpty()) "" else scopes.joinToString(", ", " (", ")")
        val scheme = security.scheme.docs.size
        val optional = if (security.docs.take(scheme).all { it.required }) "" else ", optional"
        val with = security.docs.drop(scheme).map { "  ${it.label}: ${it.type}${if (it.required) "" else " (optional)"}" }
        val login = stepUp?.let { " [$it]" } ?: ""
        return (lines.take(1) + "  security: ${security.scheme}$asked$login$optional" + with + lines.drop(1)).joinToString("\n")
    }

    override fun toString(): String = endpoint.toString()
}

fun <C, I, E, O> Secured<C, I, E, O>.documented(
    summary: String? = documentation.summary,
    description: String? = documentation.description,
    tags: List<String> = documentation.tags,
    id: String? = documentation.id,
    deprecated: Boolean = documentation.deprecated,
): Secured<C, I, E, O> = Secured(security, scopes, endpoint.documented(summary, description, tags, id, deprecated), stepUp)

fun <C, I, E, O> Endpoint<I, E, O>.secured(security: Security<C, Security.Kind>): Secured<C, I, E, O> = Secured(security, [], this)

/** The scopes that a token needs for this endpoint. Only a security with OAuth 2 in it takes them. */
fun <C, I, E, O> Endpoint<I, E, O>.secured(
    security: Security<C, Security.Scoped>,
    scope: String,
    vararg scopes: String,
): Secured<C, I, E, O> = Secured(security, setOf(scope) + scopes, this)

/**
 * This endpoint, asking for the login that [stepUp] says: `.secured(oauth, "pay").stepUp(StepUp(maxAge = 5.minutes))`.
 * The [Authentication] of the security says the login behind a principal: a token of OAuth 2, or a session.
 */
fun <C, I, E, O> Secured<C, I, E, O>.stepUp(stepUp: StepUp): Secured<C, I, E, O> = Secured(security, scopes, endpoint, stepUp)

/**
 * The login that one endpoint asks for, when it is more than the rest of the API asks: how the user was authenticated, how
 * long ago, or both (RFC 9470). `.secured(oauth, "pay").stepUp(StepUp(acr = ["urn:example:mfa"], maxAge = 5.minutes))`.
 *
 * [acr] holds the authentication context classes that the endpoint accepts, the preferred one first. A token passes with any
 * one of them, compared as text: the standard knows no order between them (RFC 9470, 3). [maxAge] is the most time since
 * the user was last authenticated. A token whose login is not known to be recent enough does not pass.
 *
 * The route answers a token that falls short with the status 401 and
 * `WWW-Authenticate: Bearer error="insufficient_user_authentication", acr_values="…", max_age="…"`, and a client gets
 * that as a [StepUpRequired]. The [Authentication] says the login of a token with `login`, and another answer with `insufficientLogin`.
 */
class StepUp(val acr: List<String> = emptyList(), val maxAge: Duration? = null) {
    init {
        require(acr.isNotEmpty() || maxAge != null) { "A step-up asks for a class of authentication, for a recent one, or for both." }
        require(maxAge == null || !maxAge.isNegative()) { "The most time since a login is not negative: $maxAge." }
        // They are sent in a quoted string, with a space between them.
        for (value in acr) require(value.isNotEmpty() && value.all { it > ' ' && it != '"' && it != '\\' && it < '\u007f' }) {
            "An authentication context class is visible ASCII without a quote or a backslash: '$value'."
        }
    }

    /** Whether a token with this login passes, at the time [now]. */
    fun metBy(login: Login, now: Instant): Boolean {
        if (acr.isNotEmpty() && login.acr !in acr) return false
        // A login whose time is not known is not a recent one. The time a token was issued is no stand-in: a refresh renews it,
        // and the time of the login stays what it was (RFC 9068, 2.2.1).
        if (maxAge != null && (login.at == null || now - login.at > maxAge)) return false
        return true
    }

    /** What a `WWW-Authenticate` says to ask for this (RFC 9470, 3). */
    internal val challenge: String
        get() = buildString {
            append("Bearer error=\"insufficient_user_authentication\"")
            if (acr.isNotEmpty()) append(", acr_values=\"").append(acr.joinToString(" ")).append('"')
            if (maxAge != null) append(", max_age=\"").append(maxAge.inWholeSeconds).append('"')
        }

    override fun equals(other: Any?): Boolean = other is StepUp && acr == other.acr && maxAge == other.maxAge
    override fun hashCode(): Int = 31 * acr.hashCode() + maxAge.hashCode()
    override fun toString(): String =
        listOfNotNull(acr.takeIf { it.isNotEmpty() }?.let { "acr: ${it.joinToString(" ")}" }, maxAge?.let { "at most $it ago" }).joinToString(", ")

    companion object {
        /** The step-up that the `WWW-Authenticate` fields of a response ask for, or `null` when none does. */
        fun asked(headers: Headers): StepUp? {
            for (field in headers.all(HeaderName.WwwAuthenticate)) {
                if (parameter(field, "error") != "insufficient_user_authentication") continue
                val acr = parameter(field, "acr_values")?.split(' ')?.filter { it.isNotEmpty() } ?: emptyList()
                val maxAge = parameter(field, "max_age")?.toLongOrNull()?.takeIf { it >= 0 }?.seconds
                // A challenge that says neither still asks for a new login: the client is told, with nothing to pass on.
                return try { StepUp(acr, maxAge ?: if (acr.isEmpty()) Duration.ZERO else null) } catch (_: IllegalArgumentException) { null }
            }
            return null
        }

        // An auth-param is `name=token` or `name="quoted string"` (RFC 9110, 11.2). None of the three has a quoted pair in it.
        private fun parameter(field: String, name: String): String? =
            Regex("(?:^|[ ,])" + name + "\\s*=\\s*(?:\"([^\"]*)\"|([^\\s,\"]+))", RegexOption.IGNORE_CASE).find(field)
                ?.let { it.groups[1]?.value ?: it.groups[2]?.value }
    }
}

/**
 * The login behind a token or a session: its authentication context class and when the user was authenticated, the `acr` and
 * `auth_time` of a token (RFC 9068, 2.2.1; OpenID Connect Core, 2). A session can keep it: it is serializable.
 */
@Serializable
data class Login(val acr: String? = null, val at: Instant? = null)

/** A server asked for another login than the one behind the token of this call: [stepUp] is what to ask the authorization server for (RFC 9470, 4). */
class StepUpRequired(val stepUp: StepUp) : Exception("The server asks for a new login of the user ($stepUp).")

/**
 * How a server turns what a security reads into a principal [P]. It is written once, and the route of
 * every endpoint that the security secures takes it: `UserApi.delete.server(sessions) { admin, id -> … }`.
 */
sealed interface Authentication<C, out P, out E> {
    val security: Security<C, Security.Kind>
}

private class Verifying<C, P, E>(
    override val security: Security<C, Security.Kind>,
    /** The error that answers a request without a credential. Null: the plain 401 answers it. Never asked when the credential may be missing. */
    val unauthenticated: (Raise<E>.() -> E)?,
    /** The scopes that a principal was granted, of a security with OAuth 2 in it. The route compares them with those of its endpoint. */
    val granted: ((P) -> Set<String>?)?,
    /** The error that answers a principal without the scopes of an endpoint. Null: the plain 403 answers it. */
    val insufficient: (Raise<E>.(Set<String>) -> E)?,
    /** The login behind a principal. The route compares it with the step-up of its endpoint. */
    val login: ((P) -> Login?)?,
    /** The error that answers a principal whose login falls short. Null: the plain 401 answers it. */
    val insufficientLogin: (Raise<E>.(StepUp) -> E)?,
    val verify: suspend Raise<E>.(C) -> P,
    /** In the place of [verify] and [login], for what is kept as one: the principal with the login behind it. */
    val verified: (suspend Raise<E>.(C) -> Verified<P>)? = null,
    /** In the place of [verify], for a token that is bound to a key: the principal with the thumbprint of that key. */
    val bound: (suspend Raise<E>.(C) -> Bound<P>)? = null,
) : Authentication<C, P, E>

/** A principal with the login behind it, as [verifiedWithLogin] reads the two at once. */
class Verified<out P>(val principal: P, val login: Login)

/**
 * An [Authentication] whose principal and login are kept together and read at once, such as a session and how its user logged in:
 * `verifiedWithLogin(cookie) { id -> store[id]?.let { Verified(it.user, it.login) } ?: raise(Unauthorized) }`.
 * The principal then need not carry the login for the endpoints with a [StepUp].
 */
fun <C, P, E> verifiedWithLogin(
    security: Security<C, Security.Required>,
    unauthenticated: (Raise<E>.() -> E)? = null,
    insufficientLogin: (Raise<E>.(asked: StepUp) -> E)? = null,
    verify: suspend Raise<E>.(credential: C) -> Verified<P>,
): Authentication<C, P, E> = Verifying(security, unauthenticated, null, null, null, insufficientLogin, { verify(it).principal }, verify)

// `unauthenticated` is a lambda with the receiver of `verify`, and not a value, for the compiler:
// it then infers `E` from the two together. With a value, `E` is the type of that value,
// and `Authentication(bearer, Unauthorized) { … raise(Forbidden) }` does not compile without type arguments.

/**
 * For a security whose credential must be there. [verify] never sees a request without one, so its credential is not null:
 * `Authentication(bearer) { token -> sessions[token] ?: raise(Unauthorized) }`.
 *
 * A request without a credential is answered with the status 401 and the `WWW-Authenticate` of the scheme, and no body.
 * [unauthenticated] says another answer, as an error of the API: `Authentication(bearer, unauthenticated = { NotFound }) { … }`.
 * An error with the status 401 gets the `WWW-Authenticate` of the scheme as well, whether [unauthenticated] or [verify] raised it.
 *
 * [login] says the login behind a principal, for the endpoints that ask for a [StepUp], and [insufficientLogin] the error of the
 * API that answers one that falls short, in the place of the plain 401: as for OAuth 2, below.
 */
fun <C, P, E> Authentication(
    security: Security<C, Security.Required>,
    unauthenticated: (Raise<E>.() -> E)? = null,
    login: ((principal: P) -> Login)? = null,
    insufficientLogin: (Raise<E>.(asked: StepUp) -> E)? = null,
    verify: suspend Raise<E>.(credential: C) -> P,
): Authentication<C, P, E> = Verifying(security, unauthenticated, null, null, login, insufficientLogin, verify)

/**
 * With OAuth 2 in the security, [granted] says the scopes of a principal, and every route compares them with the scopes that its
 * endpoint asks for: `Authentication(oauth, granted = { it.scopes }) { token -> access.verify(token) }`. No verification can
 * forget them, and none compares them itself.
 *
 * A principal without all of them is answered with the status 403 and
 * `WWW-Authenticate: Bearer error="insufficient_scope", scope="…"`, the scopes of the endpoint (RFC 6750, 3.1), and no body.
 * [insufficient] says another answer, as an error of the API, and is told the scopes that are missing; an error with the status 403
 * gets the same header.
 *
 * A token that [verify] refuses with an error of the status 401 is answered with `Bearer error="invalid_token"`, and a request
 * without a token with `Bearer` alone, as the standard has them.
 *
 * [login] says the login behind a principal, for the endpoints that ask for a [StepUp]:
 * `login = { Login(it.acr, it.authTime) }`. The route of such an endpoint cannot be made without it:
 * that is an `IllegalStateException` at run time, when the route is created. A login that falls short is answered with the
 * status 401 and what to ask for (RFC 9470, 3), and no body. [insufficientLogin] says another answer, as an error of the API;
 * an error with the status 401 gets the same header.
 */
fun <C, P, E> Authentication(
    security: Security<C, Security.RequiredScoped>,
    granted: (principal: P) -> Set<String>,
    unauthenticated: (Raise<E>.() -> E)? = null,
    insufficient: (Raise<E>.(missing: Set<String>) -> E)? = null,
    login: ((principal: P) -> Login)? = null,
    insufficientLogin: (Raise<E>.(asked: StepUp) -> E)? = null,
    verify: suspend Raise<E>.(credential: C) -> P,
): Authentication<C, P, E> = Verifying(security, unauthenticated, granted, insufficient, login, insufficientLogin, verify)

/**
 * As for OAuth 2, for tokens that are bound to a key (RFC 9449). [verify] says the principal of a token and the key that the
 * token is bound to, `Bound(claims, claims.confirmation)`, and the route checks the proof of the request against that key
 * before anything else: see [DPoP]. A handler never runs for a token whose key was not proved.
 *
 * [scopes] is what `granted` is for OAuth 2. It has a name of its own so that the compiler still says which security is wrong
 * when the scopes of a principal are said for a scheme that has none: with two functions that take `granted`, it says only that it cannot infer a type.
 */
fun <P, E> Authentication(
    security: DPoP,
    scopes: (principal: P) -> Set<String>,
    unauthenticated: (Raise<E>.() -> E)? = null,
    insufficient: (Raise<E>.(missing: Set<String>) -> E)? = null,
    login: ((principal: P) -> Login)? = null,
    insufficientLogin: (Raise<E>.(asked: StepUp) -> E)? = null,
    verify: suspend Raise<E>.(token: String) -> Bound<P>,
): Authentication<String, P, E> = Verifying(security, unauthenticated, scopes, insufficient, login, insufficientLogin, { verify(it).principal }, bound = verify)

/**
 * For a security whose credential may be missing: see [optional]. Nobody is answered before [verify],
 * and it gets null where the request has no credential: `Authentication(bearer.optional()) { token -> token?.let { sessions[it] } }`.
 */
fun <C, P, E> Authentication(security: Security<C, Security.Optional>, verify: suspend Raise<E>.(credential: C) -> P): Authentication<C, P, E> =
    Verifying(security, null, null, null, null, null, verify)

/**
 * As for OAuth 2 whose token must be there. [granted] is `null` for the principal of a request without a token, which is asked for
 * no scopes: nobody is refused for not having a token, as [optional] says. `granted = { user -> user?.scopes }`.
 * [login] is `null` for that principal as well, which is asked for no login.
 */
fun <C, P, E> Authentication(
    security: Security<C, Security.OptionalScoped>,
    granted: (principal: P) -> Set<String>?,
    insufficient: (Raise<E>.(missing: Set<String>) -> E)? = null,
    login: ((principal: P) -> Login?)? = null,
    insufficientLogin: (Raise<E>.(asked: StepUp) -> E)? = null,
    verify: suspend Raise<E>.(credential: C) -> P,
): Authentication<C, P, E> = Verifying(security, null, granted, insufficient, login, insufficientLogin, verify)

private fun <C, P, I, E, O> Secured<C, I, E, O>.route(
    authentication: Authentication<C, P, E>,
    handler: suspend Raise<E>.(P, Incoming) -> O,
): Route = authenticatedRoute(this, security, scopes, stepUp, authentication,
    endpoint.errors::encode, endpoint.errors::malformedResponse,
) { principal, message -> endpoint.output.encode(handler(principal, message), message.headers.all("Accept")) }

internal fun <C, P, E> authenticatedRoute(
    operation: Operation,
    security: Security<C, Security.Kind>,
    scopes: Set<String>,
    stepUp: StepUp?,
    authentication: Authentication<C, P, E>,
    failure: (E, List<String>) -> Response,
    malformed: (List<Problem>, List<String>) -> Response?,
    handler: suspend Raise<E>.(P, Incoming) -> Response,
): Route {
    val endpoint = operation
    // Checked when the route is created. Two securities can read the same type, so the compiler cannot tell them apart.
    check(authentication.security == security) { "$endpoint is secured with $security, and this authentication verifies ${authentication.security}." }
    @Suppress("UNCHECKED_CAST") // `Verifying` is the only authentication there is.
    val verifying = authentication as Verifying<C, P, E>
    val verify = verifying.verify
    val unauthenticated = verifying.unauthenticated
    val granted = verifying.granted.takeIf { scopes.isNotEmpty() }
    val insufficient = verifying.insufficient
    val stepUp = stepUp
    val login = verifying.login
    val verified = verifying.verified
    val insufficientLogin = verifying.insufficientLogin
    check(stepUp == null || login != null || verified != null) {
        "$endpoint asks for a login ($stepUp), and this authentication does not say the login of a principal: `Authentication(…, login = { … })`."
    }
    val bound = verifying.bound
    // The types say it already: only the authentication of a `DPoP` takes one. Checked again where the route is created, because a
    // handler that runs for a token whose key was not proved is what this security is there to prevent.
    val dpop = security.scheme as? DPoP
    check(dpop == null || (security === dpop && bound != null)) {
        "$endpoint takes tokens that are bound to a key, and this authentication does not say the key of a token: `Authentication(dpop, granted = { … }) { token -> Bound(…, thumbprint) }`."
    }
    val challenge = security.challenge
    val notLetIn = Response(Status.Unauthorized, headers = if (challenge == null) Headers.Empty else ["WWW-Authenticate" to challenge])
    val whole = Challenges(challenge, stepUp, scopes)
    // A security that takes a token in two ways says an error in the challenge of the way that the token came (RFC 9449, 7.2).
    val asDPoP = dpop?.let { Challenges(it.bound, stepUp, scopes) }
    val asBearer = dpop?.let { Challenges(it.oauth.challenge, stepUp, scopes) }
    // The name of the API is where its clients send, whatever is in front of this server.
    val known = dpop?.let { requestOrNull(Method.GET, it.oauth.resource)?.origin }
    return Route(operation) { request ->
        val message = operation.match(request) ?: return@Route null
        security.scheme.refusal(request)?.let { return@Route it }
        var broken = false
        var given = false
        var short = false
        var stale = false
        var nextNonce: String? = null
        var said = whole
        val response = answerResponse(request.accept, malformed) {
            arrow.core.raise.recover({
                val credential = try {
                    security.read(message)
                } catch (e: Rejected) {
                    // A credential or a part of the security that cannot be read is a request that cannot be read (RFC 9110, 15.5.1),
                    // and not a request without a credential: the errors of the endpoint say which error that is.
                    broken = e.problems.any { it.location == In.Header && it.name == AUTHORIZATION }
                    throw Unreadable(e.problems)
                }
                // Only a security whose credential must be there reads none. Its authentication says which error answers that, or the plain 401 does.
                if (credential === NoCredential) {
                    if (unauthenticated == null) return@Route notLetIn
                    raise(unauthenticated())
                }
                given = credential != null
                var together: Login? = null
                @Suppress("UNCHECKED_CAST")
                val principal = when {
                    bound != null && dpop != null -> {
                        val asBound = request.headers[AUTHORIZATION]?.trim()?.startsWith("DPoP", ignoreCase = true) == true
                        said = if (asBound) asDPoP!! else asBearer!!
                        val answer = bound(credential as C)
                        val thumbprint = answer.thumbprint
                        // Bound tokens must use DPoP and unbound tokens must use Bearer (RFC 9449, 7.1–2).
                        if (asBound == (thumbprint == null)) return@Route Response(Status.Unauthorized, headers = ["WWW-Authenticate" to said.refusedToken!!])
                        if (thumbprint != null) {
                            val shown = Shown(request.headers.all("DPoP"), request.method, known, request.path, credential as String, thumbprint)
                            when (val proof = dpop.proves(shown)) {
                                DPoP.Proof.Invalid -> return@Route Response(Status.Unauthorized, ["WWW-Authenticate" to said.saying("error=\"invalid_dpop_proof\"")])
                                // RFC 9449, 9. Challenge before reading the input or accepting a WebSocket.
                                is DPoP.Proof.UseNonce -> return@Route Response(Status.Unauthorized,
                                    ["WWW-Authenticate" to said.saying("error=\"use_dpop_nonce\"")]).withNonce(proof.nonce)
                                is DPoP.Proof.Valid -> nextNonce = proof.nextNonce
                            }
                        }
                        answer.principal
                    }
                    verified == null -> verify(credential as C)
                    else -> verified(credential as C).let { together = it.login; it.principal }
                }
                if (granted != null) {
                    val missing = granted(principal)?.let { scopes - it }
                    if (!missing.isNullOrEmpty()) {
                        if (insufficient == null) return@Route said.notAllowed
                        short = true
                        raise(insufficient(missing))
                    }
                }
                if (stepUp != null) {
                    val behind = if (verified == null) login!!(principal) else together
                    if (behind != null && !stepUp.metBy(behind, Clock.System.now())) {
                        if (insufficientLogin == null) return@Route said.steppedUp
                        stale = true
                        raise(insufficientLogin(stepUp))
                    }
                }
                handler(principal, message)
            }) { error: E -> failure(error, request.accept) }
        }
        // A WebSocket upgrade is a 101 here, including when the engine will write a successful CONNECT.
        nextNonce?.let { if (response.webSocket != null || response.status.code in 200..299) return@Route response.withNonce(it) }
        // A 401 names the scheme, whoever raised it.
        val named = challenge == null || response.status != Status.Unauthorized || "WWW-Authenticate" in response.headers
        val told = said.invalid == null || !broken || response.status != Status.BadRequest || "WWW-Authenticate" in response.headers
        when {
            stale && said.stepUpChallenge != null && response.status == Status.Unauthorized && "WWW-Authenticate" !in response.headers ->
                response.copy(headers = response.headers + ("WWW-Authenticate" to said.stepUpChallenge))
            !named -> response.copy(headers = response.headers + ("WWW-Authenticate" to if (given) said.refusedToken!! else challenge))
            !told -> response.copy(headers = response.headers + ("WWW-Authenticate" to said.invalid))
            short && response.status == Status.Forbidden && "WWW-Authenticate" !in response.headers -> response.copy(headers = response.headers + ("WWW-Authenticate" to said.lacking))
            else -> response
        }
    }
}

// RFC 9449, 8.2 and 9. Send one nonce and prevent a cache from serving it to another request.
private fun Response.withNonce(nonce: String): Response =
    copy(headers = headers.without("DPoP-Nonce") + ("DPoP-Nonce" to nonce) + ("Cache-Control" to "no-store"))

/** What `WWW-Authenticate` says for each way that a request is refused, next to what the [challenge] of the scheme says already. */
private class Challenges(private val challenge: String?, stepUp: StepUp?, scopes: Set<String>) {
    // A token that cannot be read is answered with `error="invalid_request"`, one that is refused with `error="invalid_token"`,
    // and one without the scopes of the endpoint with `error="insufficient_scope"` and those scopes (RFC 6750, 3.1; RFC 9449, 7.1).
    // A request without a token is told no error (RFC 6750, 3). No other scheme has an error code.
    private val token = challenge != null && (challenge == "Bearer" || challenge.startsWith("Bearer ") || challenge.startsWith("DPoP "))

    // An error is said next to what the challenge says already: where the metadata of the resource is (RFC 9728, 5.1).
    fun saying(error: String): String = if (challenge == "Bearer") "Bearer $error" else "$challenge, $error"

    // A principal whose login falls short is answered as one that is not let in. A token is told what to ask for
    // (RFC 9470, 3); the standard has no such words for a scheme without a challenge, such as a cookie.
    val stepUpChallenge: String? = if (token) stepUp?.challenge?.let { saying(it.removePrefix("Bearer ")) } else challenge
    val steppedUp = Response(Status.Unauthorized, headers = if (stepUpChallenge == null) Headers.Empty else ["WWW-Authenticate" to stepUpChallenge])
    val invalid: String? = if (token) saying("error=\"invalid_request\"") else null
    val refusedToken: String? = if (token) saying("error=\"invalid_token\"") else challenge
    val lacking: String = "error=\"insufficient_scope\", scope=\"${scopes.joinToString(" ")}\"".let { if (token) saying(it) else "Bearer $it" }
    val notAllowed = Response(Status.Forbidden, headers = ["WWW-Authenticate" to lacking])
}

/** The response as the endpoint reads it. A 401 that asks for another login is a [StepUpRequired], whatever the endpoint declares for a 401. */
context(raise: Raise<E>)
private suspend fun <E, O> Secured<*, *, E, O>.decode(response: Response): O {
    if (response.status == Status.Unauthorized) StepUp.asked(response.headers)?.let {
        response.body.discard()
        throw StepUpRequired(it)
    }
    return endpoint.decode(response)
}

/** The server: [authentication] turns what the security reads into a principal first, and then the input is read. */
fun <C, P, I, E, O> Secured<C, I, E, O>.server(authentication: Authentication<C, P, E>, handler: suspend Raise<E>.(P, I) -> O): Route {
    // Nothing of a body is read for a caller that is not let in.
    val receive = endpoint.input.receiver()
    return route(authentication) { principal, message -> handler(principal, receive(message)) }
}

/** An endpoint without an input: its handler takes the principal alone. */
@JvmName("serverOfUnit")
fun <C, P, E, O> Secured<C, Unit, E, O>.server(authentication: Authentication<C, P, E>, handler: suspend Raise<E>.(P) -> O): Route =
    route(authentication) { principal, _ -> handler(principal) }

/** The client: the function that the endpoint is without security. [credential] is asked for every call. */
fun <C, I, E, O> Secured<C, I, E, O>.client(http: HttpClient, credential: suspend () -> C): suspend Raise<E>.(I) -> O {
    endpoint.requireWhole()
    return { input -> http.exchange(encode(input, credential())) { decode(it) } }
}

@JvmName("clientOfUnit")
fun <C, E, O> Secured<C, Unit, E, O>.client(http: HttpClient, credential: suspend () -> C): suspend Raise<E>.() -> O {
    endpoint.requireWhole()
    return { http.exchange(encode(Unit, credential())) { decode(it) } }
}

// A response that is a stream is read in a block: see [Streaming].

@JvmName("clientOfStream")
fun <C, I, E, A> Secured<C, I, E, Flow<A>>.client(http: HttpClient, credential: suspend () -> C): Streaming<I, E, Flow<A>> = streaming(http, credential)

@JvmName("clientOfUnitStream")
fun <C, E, A> Secured<C, Unit, E, Flow<A>>.client(http: HttpClient, credential: suspend () -> C): Streaming<Unit, E, Flow<A>> = streaming(http, credential)

/** The client that takes a block, for any secured endpoint: see [Endpoint.streaming]. */
fun <C, I, E, O> Secured<C, I, E, O>.streaming(http: HttpClient, credential: suspend () -> C): Streaming<I, E, O> =
    Streaming(http, { input, handler -> handler(encode(input, credential())) }, { decode(it) })

// The call, with the client in the context: see `Endpoint.invoke`. A call has no place for a credential, so it is the one
// that the client was given once: `client.with(bearer) { token() }`. A client that was given none for the security of the
// endpoint cannot call it, which the compiler does not see: it is an `IllegalStateException` when the call is made.
// A credential that may be missing, `bearer.optional()`, is the one of `bearer` when the client was given that, and else none.
// `client(http) { credential }` still takes its credential, and is refused by the compiler without one.

/** How [http] sends a call with the security of this endpoint: see [HttpClient.with] and [HttpClient.sending]. */
private fun <C> Secured<C, *, *, *>.sender(http: HttpClient): suspend (Call<C>) -> Response =
    http.sender(security) ?: security.whenNotGiven(http)
        ?: error("$endpoint is secured with $security, and this client was given no credential for it: `client.with(security) { … }`.")

/** The call of [input] with the credential that [http] was given, sent as the client was told to send it. */
private suspend fun <C, I, A> Secured<C, I, *, *>.exchange(http: HttpClient, input: I, read: suspend (Response) -> A): A {
    val send = sender(http)
    return http.exchange({ handler -> send(Call({ encode(input, it) }, handler)) }, read)
}

/** The whole response of this endpoint to [input], from the client in the context and with the credential that it was given. */
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <C, I, E, O> Secured<C, I, E, O>.invoke(input: I): O {
    endpoint.requireWholeCall()
    return exchange(http, input) { decode(it) }
}

@JvmName("callOfUnit")
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <C, E, O> Secured<C, Unit, E, O>.invoke(): O {
    endpoint.requireWholeCall()
    return exchange(http, Unit) { decode(it) }
}

/** The response for as long as [block] runs: the call for a response that is a stream, or that has one inside. */
@JvmName("callInBlock")
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <C, I, E, O, R> Secured<C, I, E, O>.invoke(input: I, block: suspend (O) -> R): R {
    return exchange(http, input) { block(decode(it)) }
}

@JvmName("callOfUnitInBlock")
context(http: HttpClient, raise: Raise<E>)
suspend operator fun <C, E, O, R> Secured<C, Unit, E, O>.invoke(block: suspend (O) -> R): R {
    return exchange(http, Unit) { block(decode(it)) }
}
