package http.oidc

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import http.Content
import http.HttpClient
import http.Request
import http.Response
import http.Status
import http.oauth.Authorization
import http.oauth.BadIdToken
import http.oauth.BadResponse
import http.oauth.Callback
import http.oauth.ClientAuthentication
import http.oauth.InMemorySessions
import http.oauth.OAuthLogin
import http.oauth.OAuthProblem
import http.oauth.Sessions
import http.Method.GET
import http.requestOrNull
import http.routes
import http.target
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.SigningKey
import io.github.nomisrev.jwt.jwkSet
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Clock

private const val ISSUER = "https://id.example.com"

private suspend fun <A> attempt(block: suspend context(Raise<OAuthProblem>) () -> A): Either<OAuthProblem, A> = either { block() }

/** A provider that answers its configuration, its keys, and the ID token that a test gave it. */
private class Provider(val key: SigningKey, val configuration: String = """{"issuer":"$ISSUER","authorization_endpoint":"$ISSUER/authorize","token_endpoint":"$ISSUER/token","jwks_uri":"$ISSUER/keys","end_session_endpoint":"$ISSUER/logout?tenant=1"}""") {
    var idToken: String? = null
    val asked = mutableListOf<String>()
    private fun json(text: String) = Response(Status.Ok, ["Content-Type" to "application/json"], Content(text))
    val http = HttpClient { request: Request ->
        val url = "${request.origin}${request.target()}"
        asked += url
        when (url) {
            "$ISSUER/.well-known/openid-configuration" -> json(configuration)
            "$ISSUER/keys" -> json(jwkSet(key).toString())
            "$ISSUER/token" -> json(buildJsonObject { put("access_token", "at"); put("token_type", "Bearer"); idToken?.let { put("id_token", it) } }.toString())
            else -> Response(Status.NotFound)
        }
    }

    /** The claims of a right token for the login [of], changed by [change]. */
    suspend fun sign(of: Authorization, key: SigningKey = this.key, change: JsonObjectBuilder.() -> Unit = {}) = sign(of.nonce, key, change)

    suspend fun sign(nonce: String?, key: SigningKey = this.key, change: JsonObjectBuilder.() -> Unit = {}) {
        val now = Clock.System.now().epochSeconds
        idToken = Jwt.sign(JsonObject.serializer(), buildJsonObject {
            put("iss", ISSUER); put("sub", "user-1"); put("aud", "app"); put("exp", now + 300); put("iat", now)
            put("nonce", nonce); put("email", "ada@example.com"); put("email_verified", true); put("groups", "a")
            change()
        }, key)
    }
}

class OpenIdClientTest {
    private val client = ClientAuthentication.Basic("app", "secret")

    private suspend fun OpenIdClient<StandardClaims>.started(): Authorization = attempt { authorization("https://app.example.com/callback", ["email"]) }.getOrNull()!!

    private suspend fun OpenIdClient<StandardClaims>.ended(login: Authorization) = attempt { exchange(login, Callback(code = "c", state = login.state)) }

    @Test
    fun `a login asks for openid with a nonce and ends with the claims of its ID token`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        assertEquals(emptyList(), provider.asked)
        val login = openId.started()
        assertEquals(true, "scope=openid+email" in login.url || "scope=openid%20email" in login.url, login.url)
        assertEquals(true, "nonce=${login.nonce!!}" in login.url)
        provider.sign(login)
        val signedIn = openId.ended(login).getOrNull()!!
        assertEquals(StandardClaims("user-1", email = "ada@example.com", emailVerified = true), signedIn.claims)
        assertEquals("at", signedIn.tokens.accessToken)
        // The configuration and the keys are read once.
        openId.ended(login)
        assertEquals(1, provider.asked.count { it.endsWith("/keys") })
        assertEquals(1, provider.asked.count { it.endsWith("openid-configuration") })
    }

    @Test
    fun `an ID token that is not of this provider for this client and this login is refused`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        val login = openId.started()
        val other = SigningKey.generate(Algorithm.ES256, "k1")
        val now = Clock.System.now().epochSeconds
        val wrong: List<Pair<String, suspend () -> Unit>> = [
            "another key" to { provider.sign(login, other) },
            "another issuer" to { provider.sign(login) { put("iss", "https://evil.example.com") } },
            "another audience" to { provider.sign(login) { put("aud", "other") } },
            "issued to another client" to { provider.sign(login) { putJsonArray("aud") { add(JsonPrimitiveOf("app")); add(JsonPrimitiveOf("other")) }; put("azp", "other") } },
            "expired" to { provider.sign(login) { put("exp", now - 300) } },
            "no exp" to { provider.sign(login) { put("exp", null as String?) } },
            "no iat" to { provider.sign(login) { put("iat", null as String?) } },
            "no sub" to { provider.sign(login) { put("sub", "") } },
            "the nonce of another login" to { provider.sign(login) { put("nonce", "another") } },
            "no nonce" to { provider.sign(login) { put("nonce", null as String?) } },
        ]
        for ([name, sign] in wrong) {
            sign()
            assertIs<BadIdToken>(openId.ended(login).leftOrNull(), name)
        }
        // No part of a token is in what is told.
        provider.sign(login, other)
        assertEquals(Either.Left(BadIdToken("Its signature is not of a key of the issuer.")), openId.ended(login))
        // An answer without an ID token is not a login with OpenID Connect.
        provider.idToken = null
        assertEquals(Either.Left(BadResponse("The answer of the token endpoint has no id_token (OpenID Connect Core, 3.1.3.3).")), openId.ended(login))
        // And a right one is still taken, with an audience of several that has this client and says so.
        provider.sign(login) { putJsonArray("aud") { add(JsonPrimitiveOf("other")); add(JsonPrimitiveOf("app")) }; put("azp", "app") }
        assertEquals("user-1", openId.ended(login).getOrNull()!!.claims.subject)
    }

    @Test
    fun `claims of a class of ones own are read and a missing one refuses the token`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val mine = OpenIdClient<Mine>(provider.http, ISSUER, client)
        val login = attempt { mine.authorization("https://app.example.com/callback", emptySet(), http.QueryParameters.Empty) }.getOrNull()!!
        provider.sign(login)
        assertEquals(Mine("user-1", "a"), attempt { mine.claims(provider.idToken!!, login.nonce) }.getOrNull())
        // A token that came with a refresh has no nonce to compare.
        assertEquals(Mine("user-1", "a"), attempt { mine.claims(provider.idToken!!, nonce = null) }.getOrNull())
        val needs = OpenIdClient<Needs>(provider.http, ISSUER, client)
        assertIs<BadIdToken>(attempt { needs.claims(provider.idToken!!, login.nonce) }.leftOrNull())
    }

    @Test
    fun `a provider without keys or with keys elsewhere in the clear is refused`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, "k1")
        val none = Provider(key, """{"issuer":"$ISSUER","authorization_endpoint":"$ISSUER/authorize","token_endpoint":"$ISSUER/token"}""")
        assertEquals(
            Either.Left(BadResponse("The metadata of $ISSUER has no jwks_uri (OpenID Connect Discovery, 3).")),
            attempt { OpenIdClient<StandardClaims>(none.http, ISSUER, client).discover(); Unit },
        )
        val clear = Provider(key, """{"issuer":"$ISSUER","authorization_endpoint":"$ISSUER/authorize","token_endpoint":"$ISSUER/token","jwks_uri":"http://keys.example.com/keys"}""")
        assertIs<BadResponse>(attempt { OpenIdClient<StandardClaims>(clear.http, ISSUER, client).discover(); Unit }.leftOrNull())
        // Keys that cannot be read say nothing of the token.
        val away = Provider(key, """{"issuer":"$ISSUER","authorization_endpoint":"$ISSUER/authorize","token_endpoint":"$ISSUER/token","jwks_uri":"$ISSUER/nowhere"}""")
        val openId = OpenIdClient<StandardClaims>(away.http, ISSUER, client)
        val login = openId.started()
        away.sign(login)
        assertIs<BadResponse>(openId.ended(login).leftOrNull())
    }

    @Test
    fun `the two routes of a login start a session of the claims`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val sessions = Sessions<String>(InMemorySessions())
        val login = OAuthLogin(OpenIdClient<StandardClaims>(provider.http, ISSUER, client), "https://app.example.com/callback", sessions)
        val app = routes(login.start(), login.callback { signedIn -> signedIn.claims.email!! })
        fun cookies(response: Response) = response.headers.all("Set-Cookie").filter { "Max-Age=0;" !in it }.joinToString("; ") { it.substringBefore(';') }

        val start = app(requestOrNull(GET, "/login")!!)
        val sent = requestOrNull(GET, start.headers["Location"]!!)!!
        assertEquals("openid", sent.query["scope"])
        provider.sign(sent.query["nonce"])
        val back = app(requestOrNull(GET, "/callback?code=c&state=${sent.query["state"]}", ["Cookie" to cookies(start)])!!)
        assertEquals(Status.SeeOther, back.status)
        assertEquals("ada@example.com", sessions.read(cookies(back).substringAfter("session=")))

        // The token of another login, which another browser started, starts no session here.
        val again = app(requestOrNull(GET, "/login")!!)
        val refused = app(requestOrNull(GET, "/callback?code=c&state=${requestOrNull(GET, again.headers["Location"]!!)!!.query["state"]}", ["Cookie" to cookies(again)])!!)
        assertEquals(Status.BadRequest, refused.status)
        assertEquals(emptyList(), refused.headers.all("Set-Cookie").filter { it.startsWith("session=") })
    }

    @Test
    fun `the logout at the provider is a URL with the client and what was given`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        assertEquals(Either.Right("$ISSUER/logout?tenant=1&client_id=app"), attempt { openId.logoutUrl() })
        assertEquals(
            Either.Right("$ISSUER/logout?tenant=1&client_id=app&id_token_hint=a.b.c&post_logout_redirect_uri=https%3A%2F%2Fapp.example.com%2F&state=s"),
            attempt { openId.logoutUrl("a.b.c", "https://app.example.com/", "s") },
        )
        val none = Provider(provider.key, """{"issuer":"$ISSUER","token_endpoint":"$ISSUER/token","jwks_uri":"$ISSUER/keys"}""")
        assertEquals(Either.Right(null), attempt { OpenIdClient<StandardClaims>(none.http, ISSUER, client).logoutUrl() })
    }
}

private fun JsonPrimitiveOf(text: String) = kotlinx.serialization.json.JsonPrimitive(text)

@kotlinx.serialization.Serializable
private data class Mine(val sub: String, val groups: String, val tenant: String = "none")

@kotlinx.serialization.Serializable
private data class Needs(val sub: String, val tenant: String)
