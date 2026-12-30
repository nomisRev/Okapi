package http.oauth

import http.Anywhere
import http.BasicCredentials
import http.Header
import http.Parts
import http.Doc
import http.Incoming
import http.Outgoing
import http.QueryParameters
import http.Case
import http.Endpoint
import http.Field
import http.GeneratedApi
import http.InForm
import http.Method.POST
import http.Output
import http.Part
import http.Secured
import http.Security
import http.Status
import http.Triple
import http.case
import http.form
import http.malformed
import http.ok
import http.oneOf
import http.optional
import http.record
import http.secured
import http.transform
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * The form that a token endpoint takes (RFC 6749, 4.1.3, 4.4.2 and 6; `code_verifier` is RFC 7636, 4.5).
 * It is one record for every grant, as it is one form on the wire: [grantType] says which of the others are there.
 *
 * Its text shows no secret, so it can be logged.
 */
data class TokenRequest(
    val grantType: String,
    val code: String? = null,
    val redirectUri: String? = null,
    val codeVerifier: String? = null,
    val refreshToken: String? = null,
    val scopes: Set<String> = emptySet(),
    /** A client that does not authenticate says who it is here, and one that authenticates in the form says it with [clientSecret] (RFC 6749, 2.3.1). */
    val clientId: String? = null,
    val clientSecret: String? = null,
) {
    override fun toString(): String = "TokenRequest(grantType=$grantType, scopes=$scopes, redirectUri=$redirectUri, clientId=$clientId)"

    companion {
        const val AUTHORIZATION_CODE = "authorization_code"
        const val CLIENT_CREDENTIALS = "client_credentials"
        const val REFRESH_TOKEN = "refresh_token"
    }
}

/**
 * How a client authenticates in `Authorization` (RFC 6749, 2.3.1), which every issuer takes. It may be missing: a client
 * also authenticates in the form, or not at all. The id and the secret are form-encoded inside it: see [ClientAuthentication.Basic].
 */
val clientBasic: Security<BasicCredentials?, Security.Optional> = Security.basic("oauth").optional()

@OptIn(GeneratedApi::class)
private val fields: Part<TokenRequest, InForm> = record(
    "TokenRequest",
    listOf("grantType", "code", "redirectUri", "codeVerifier", "refreshToken", "scopes", "clientId", "clientSecret"),
    listOf(
        Field.string("grant_type"),
        Field.string("code").optional(),
        Field.string("redirect_uri").optional(),
        Field.string("code_verifier").optional(),
        Field.string("refresh_token").optional(),
        Field.string("scope").optional().transform({ it.scopes() }, { scopes: Set<String> -> scopes.takeIf { it.isNotEmpty() }?.joinToString(" ") }),
        Field.string("client_id").optional(),
        Field.string("client_secret").optional(),
    ),
    take = { arrayOf(it.grantType, it.code, it.redirectUri, it.codeVerifier, it.refreshToken, it.scopes, it.clientId, it.clientSecret) },
    build = {
        @Suppress("UNCHECKED_CAST")
        TokenRequest(it[0] as String, it[1] as String?, it[2] as String?, it[3] as String?, it[4] as String?, it[5] as Set<String>, it[6] as String?, it[7] as String?)
    },
)

// A refusal is a 400, and a client that is not known may be told so with a 401 (RFC 6749, 5.2). A form that cannot be read is `invalid_request`.
@OptIn(GeneratedApi::class)
private val refusals: Output<OAuthError> = oneOf(
    listOf<Case<OAuthError>>(case(Status.BadRequest, oauthJson()), case(Status.Unauthorized, oauthJson())),
) { if (it.error == OAuthError.INVALID_CLIENT) 1 else 0 }
    .malformed { problems -> OAuthError(OAuthError.INVALID_REQUEST, problems.joinToString("; ") { it.message }) }

/**
 * The token endpoint of an issuer (RFC 6749, 3.2), as an endpoint of this library: [OAuthClient] calls it, and an issuer in a test serves it,
 * `tokenEndpoint().server(Authentication(clientBasic) { it }) { client, request -> … }`.
 */
fun tokenEndpoint(path: String = "token"): Secured<BasicCredentials?, TokenRequest, OAuthError, Tokens> =
    Endpoint(POST, path, ok(tokens), refusals) { form(fields) }.secured(clientBasic)

// An answer with a token says that nothing keeps it (RFC 6749, 5.1). A client reads the answer of an issuer that does not say so.
private val tokens: Part<Tokens, Anywhere> =
    Parts.Triple(Header.string("Cache-Control").optional(), Header.string("Pragma").optional(), oauthJson<Tokens>())
        .transform({ it.third }, { tokens: Tokens -> kotlin.Triple("no-store", "no-cache", tokens) })

// ---- What the client sends and reads. One form for its three endpoints, as it authenticates alike at each (RFC 7009, 2.1; RFC 8628, 3.1).

/** Its text shows nothing: every member but the grant is a secret or leads to one. */
internal data class ClientForm(
    val grantType: String? = null,
    val code: String? = null,
    val redirectUri: String? = null,
    val codeVerifier: String? = null,
    val refreshToken: String? = null,
    val scopes: Set<String> = emptySet(),
    val clientId: String? = null,
    val clientSecret: String? = null,
    val clientAssertionType: String? = null,
    val clientAssertion: String? = null,
    val deviceCode: String? = null,
    val token: String? = null,
    val tokenTypeHint: String? = null,
    /** The APIs that the token is for, a `resource` each (RFC 8707, 2). */
    val resources: List<String> = emptyList(),
) {
    override fun toString(): String = "ClientForm(grantType=$grantType)"
}

@OptIn(GeneratedApi::class)
private val clientFields: Part<ClientForm, InForm> = record(
    "ClientForm",
    listOf("grantType", "code", "redirectUri", "codeVerifier", "refreshToken", "scopes", "clientId", "clientSecret", "clientAssertionType", "clientAssertion", "deviceCode", "token", "tokenTypeHint", "resources"),
    listOf(
        Field.string("grant_type").optional(),
        Field.string("code").optional(),
        Field.string("redirect_uri").optional(),
        Field.string("code_verifier").optional(),
        Field.string("refresh_token").optional(),
        Field.string("scope").optional().transform({ it.scopes() }, { scopes: Set<String> -> scopes.takeIf { it.isNotEmpty() }?.joinToString(" ") }),
        Field.string("client_id").optional(),
        Field.string("client_secret").optional(),
        Field.string("client_assertion_type").optional(),
        Field.string("client_assertion").optional(),
        Field.string("device_code").optional(),
        Field.string("token").optional(),
        Field.string("token_type_hint").optional(),
        Field.string("resource").list(),
    ),
    take = { arrayOf(it.grantType, it.code, it.redirectUri, it.codeVerifier, it.refreshToken, it.scopes, it.clientId, it.clientSecret, it.clientAssertionType, it.clientAssertion, it.deviceCode, it.token, it.tokenTypeHint, it.resources) },
    build = {
        @Suppress("UNCHECKED_CAST")
        ClientForm(
            it[0] as String?, it[1] as String?, it[2] as String?, it[3] as String?, it[4] as String?, it[5] as Set<String>, it[6] as String?,
            it[7] as String?, it[8] as String?, it[9] as String?, it[10] as String?, it[11] as String?, it[12] as String?, it[13] as List<String>,
        )
    },
)

// An answer is looked at before it is believed. A refusal with a 403 is read as one with a 400: issuers answer it for a client that
// may not use a grant.
@OptIn(GeneratedApi::class)
private val anyRefusal: Output<OAuthError> = oneOf(
    listOf<Case<OAuthError>>(case(Status.BadRequest, oauthJson()), case(Status.Unauthorized, oauthJson()), case(Status.Forbidden, oauthJson())),
) { if (it.error == OAuthError.INVALID_CLIENT) 1 else 0 }

internal fun tokenAnswers(path: String): Secured<BasicCredentials?, ClientForm, OAuthError, TokenAnswer> =
    Endpoint(POST, path, ok(oauthJson<TokenAnswer>()), anyRefusal) { form(clientFields) }.secured(clientBasic)

/** A 200 says that the token is of no use now, also when it was not known (RFC 7009, 2.2). What comes with it is not read. */
internal fun revocations(path: String): Secured<BasicCredentials?, ClientForm, OAuthError, Status.Ok> =
    Endpoint(POST, path, case(Status.Ok), anyRefusal) { form(clientFields) }.secured(clientBasic)

internal fun deviceAuthorizations(path: String): Secured<BasicCredentials?, ClientForm, OAuthError, DeviceAnswer> =
    Endpoint(POST, path, ok(oauthJson<DeviceAnswer>()), anyRefusal) { form(clientFields) }.secured(clientBasic)

/** An issuer says what it knows of a token as JSON (RFC 7662, 2.2), and what it adds of its own is kept. */
internal fun introspections(path: String): Secured<BasicCredentials?, ClientForm, OAuthError, JsonObject> =
    Endpoint(POST, path, ok(oauthJson<JsonObject>()), anyRefusal) { form(clientFields) }.secured(clientBasic)

// The request of a login as a form: the parameters of the authorization endpoint, whichever they are (RFC 9126, 2.1).
private object Pairs : Part<QueryParameters, InForm> {
    override val docs: List<Doc> = emptyList()
    override fun read(message: Incoming): QueryParameters = message.query
    override fun write(value: QueryParameters, message: Outgoing) {
        message.query.addAll(value)
    }
}

/** A reference to the request that was pushed, and for how many seconds it holds (RFC 9126, 2.2). */
@Serializable
internal class PushedAnswer(
    @SerialName("request_uri") val requestUri: String = "",
    @SerialName("expires_in") @Serializable(with = LenientSeconds::class) val expiresIn: Long? = null,
)

/** The issuer answers a request that it took with 201 (RFC 9126, 2.2), and one that it refuses as the token endpoint does (2.3). */
internal fun pushedAuthorizations(path: String): Secured<BasicCredentials?, QueryParameters, OAuthError, PushedAnswer> =
    Endpoint(POST, path, case(Status.Created, oauthJson<PushedAnswer>()), anyRefusal) { form(Pairs) }.secured(clientBasic)
