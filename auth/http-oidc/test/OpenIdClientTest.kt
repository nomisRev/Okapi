package http.oidc

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import http.Content
import http.HttpClient
import http.Login
import http.QueryParameters
import http.StepUp
import http.Request
import http.Response
import http.Status
import http.oauth.Authorization
import http.oauth.BadIdToken
import http.oauth.IdTokenChecks
import http.oauth.BadResponse
import http.oauth.Callback
import http.oauth.ClientAuthentication
import http.oauth.InMemorySessions
import http.oauth.OAuthLogin
import http.oauth.OAuthProblem
import http.oauth.Sessions
import http.Method.GET
import http.Method.POST
import http.requestOrNull
import http.routes
import http.target
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.DecryptionKey
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.encrypt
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
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val ISSUER = "https://id.example.com"

private suspend fun <A> attempt(block: suspend context(Raise<OAuthProblem>) () -> A): Either<OAuthProblem, A> = either { block() }

/** A provider that answers its configuration, its keys, and the ID token that a test gave it. */
private class Now(var instant: kotlin.time.Instant) : Clock {
    override fun now(): kotlin.time.Instant = instant
}

private class Provider(val key: SigningKey, val configuration: String = """{"issuer":"$ISSUER","authorization_endpoint":"$ISSUER/authorize","token_endpoint":"$ISSUER/token","jwks_uri":"$ISSUER/keys","userinfo_endpoint":"$ISSUER/userinfo","end_session_endpoint":"$ISSUER/logout?tenant=1"}""") {
    var idToken: String? = null
    var userInfo: Response = Response(Status.NotFound)
    val bearers = mutableListOf<String?>()
    val asked = mutableListOf<String>()
    private fun json(text: String) = Response(Status.Ok, ["Content-Type" to "application/json"], Content(text))
    val http = HttpClient { request: Request ->
        val url = "${request.origin}${request.target()}"
        asked += url
        when (url) {
            "$ISSUER/.well-known/openid-configuration" -> json(configuration)
            "$ISSUER/keys" -> json(jwkSet(key).toString())
            "$ISSUER/userinfo" -> userInfo.also { bearers += request.headers["Authorization"] }
            "$ISSUER/token" -> json(buildJsonObject { put("access_token", "at"); put("token_type", "Bearer"); idToken?.let { put("id_token", it) } }.toString())
            else -> Response(Status.NotFound)
        }
    }

    /** The claims of a right token for the login [of], changed by [change]. */
    suspend fun sign(of: Authorization, key: SigningKey = this.key, change: JsonObjectBuilder.() -> Unit = {}) = sign(of.nonce, key, change = change)

    suspend fun sign(nonce: String?, key: SigningKey = this.key, type: String = "JWT", change: JsonObjectBuilder.() -> Unit = {}) {
        val now = Clock.System.now().epochSeconds
        idToken = Jwt.sign(JsonObject.serializer(), buildJsonObject {
            put("iss", ISSUER); put("sub", "user-1"); put("aud", "app"); put("exp", now + 300); put("iat", now)
            if (nonce != null) put("nonce", nonce)
            put("email", "ada@example.com"); put("email_verified", true); put("groups", "a")
            change()
        }, key, type)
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
        // A token for this client and another is taken by a client that was told to trust the other, when it says that it was
        // issued to this one (OpenID Connect Core, 3.1.3.7, 3 and 4).
        provider.sign(login) { putJsonArray("aud") { add(JsonPrimitiveOf("other")); add(JsonPrimitiveOf("app")) }; put("azp", "app") }
        assertEquals(Either.Left(BadIdToken("It is for an audience that this client does not trust.")), openId.ended(login))
        val trusting = OpenIdClient<StandardClaims>(provider.http, ISSUER, client, idTokens = IdTokenChecks(trustedAudiences = setOf("other")))
        val again = trusting.started()
        provider.sign(again) { putJsonArray("aud") { add(JsonPrimitiveOf("other")); add(JsonPrimitiveOf("app")) }; put("azp", "app") }
        assertEquals("user-1", trusting.ended(again).getOrNull()!!.claims.subject)
        // An `azp` is asked of no token (errata set 2, 3.1.3.7, 4), and one that is there is this client (5).
        val third = trusting.started()
        provider.sign(third) { putJsonArray("aud") { add(JsonPrimitiveOf("other")); add(JsonPrimitiveOf("app")) } }
        assertEquals("user-1", trusting.ended(third).getOrNull()!!.claims.subject)
        val fourth = trusting.started()
        provider.sign(fourth) { putJsonArray("aud") { add(JsonPrimitiveOf("other")); add(JsonPrimitiveOf("app")) }; put("azp", "other") }
        assertEquals(Either.Left(BadIdToken("It was issued to another client.")), trusting.ended(fourth))
        // An array of this client alone is an audience of one.
        provider.sign(login) { putJsonArray("aud") { add(JsonPrimitiveOf("app")) } }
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
        val sessions = Sessions<String>(InMemorySessions(Clock.System))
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
    fun `the plain client of a provider checks the ID token of a login and of a refresh too`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val oauth = http.oauth.OAuthClient(provider.http, ISSUER, client)
        val login = attempt { oauth.authorization("https://app.example.com/callback", ["openid"]) }.getOrNull()!!
        provider.sign("of-another-login")
        assertEquals(Either.Left(BadIdToken("The nonce is not the one of this login.")), attempt { oauth.exchange(login, Callback(code = "c", state = login.state)) })
        provider.idToken = null
        assertIs<BadResponse>(attempt { oauth.exchange(login, Callback(code = "c", state = login.state)) }.leftOrNull())
        provider.sign(login)
        assertEquals(provider.idToken, attempt { oauth.exchange(login, Callback(code = "c", state = login.state)) }.getOrNull()!!.idToken)

        // A refresh may answer a new ID token, which has no nonce to compare, and is checked for the rest.
        provider.sign(nonce = null)
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        val refreshed = attempt { openId.signedIn(oauth.refresh("r")) }.getOrNull()!!
        assertEquals("user-1", refreshed!!.subject)
        // The same user as the login, or it is not taken (OpenID Connect Core, 12.2).
        assertEquals("user-1", attempt { openId.signedIn(oauth.refresh("r"), subject = "user-1") }.getOrNull()!!.subject)
        assertEquals(Either.Left(BadIdToken("It is about another user than the login (OpenID Connect Core, 12.2).")), attempt { openId.signedIn(oauth.refresh("r"), subject = "user-2") })
        // The refresh token is spent by now: an ID token that does not hold is left out, and the tokens are not lost.
        provider.sign(nonce = null, key = SigningKey.generate(Algorithm.ES256, "k1"))
        val kept = attempt { oauth.refresh("r") }.getOrNull()!!
        assertEquals("at", kept.accessToken)
        assertEquals(null, kept.idToken)
        // And the caller is told why, once; not when the ID token holds, and not when the provider sent none.
        val told = mutableListOf<OAuthProblem>()
        assertEquals(null, attempt { oauth.refresh("r") { told += it } }.getOrNull()!!.idToken)
        assertEquals(listOf<OAuthProblem>(BadIdToken("Its signature is not of a key of the issuer.")), told)
        provider.sign(nonce = null)
        assertEquals(provider.idToken, attempt { oauth.refresh("r") { told += it } }.getOrNull()!!.idToken)
        provider.idToken = null
        assertEquals(null, attempt { oauth.refresh("r") { told += it } }.getOrNull()!!.idToken)
        assertEquals(1, told.size)
        provider.sign(nonce = null, key = SigningKey.generate(Algorithm.ES256, "k1"))
        // At a login it is refused.
        assertEquals(Either.Left(BadIdToken("Its signature is not of a key of the issuer.")), attempt { oauth.exchange(login, Callback(code = "c", state = login.state)) })
    }

    @Test
    fun `another token that the provider signed for this client is no ID token`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val oauth = OpenIdClient<StandardClaims>(provider.http, ISSUER, client).oauth
        val other = Either.Left(BadIdToken("It is a token of another type."))
        provider.sign(nonce = null)
        assertEquals("user-1", attempt { oauth.idTokenClaims(provider.idToken!!, null) }.getOrNull()!!["sub"]!!.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        provider.sign(nonce = null, type = "at+jwt")
        assertEquals(other, attempt { oauth.idTokenClaims(provider.idToken!!, null) })
        provider.sign(nonce = null, type = "application/AT+JWT")
        assertEquals(other, attempt { oauth.idTokenClaims(provider.idToken!!, null) })
        provider.sign(nonce = null) { put("events", buildJsonObject { }) }
        assertEquals(other, attempt { oauth.idTokenClaims(provider.idToken!!, null) })
    }

    @Test
    fun `the hash of the access token and the time of the login are compared when they are there`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        val login = openId.started()
        // base64url of the left half of SHA-256 of `at`, the access token of the provider.
        val hash = "sda5G2fCr6XjIpiNlGJjjQ"
        provider.sign(login) { put("at_hash", hash) }
        assertEquals(true, openId.ended(login).isRight())
        provider.sign(login) { put("at_hash", "of-another-access-token") }
        assertEquals(Either.Left(BadIdToken("Its at_hash is not of the access token that came with it.")), openId.ended(login).map { })

        // A login that asks with `max_age` is told when the user logged in, and that is not longer ago.
        val recent = attempt { openId.authorization("https://app.example.com/callback", maxAge = 5.minutes) }.getOrNull()!!
        assertEquals(300L, recent.maxAge)
        val now = Clock.System.now().epochSeconds
        provider.sign(recent) { put("auth_time", now - 60) }
        assertEquals(true, openId.ended(recent).isRight())
        // The login behind the tokens is read for a session to keep, and a step-up asks the provider with the same two parameters.
        provider.sign(recent) { put("auth_time", now - 60); put("acr", "urn:mfa") }
        assertEquals(Either.Right(Login("urn:mfa", Instant.fromEpochSeconds(now - 60))), openId.ended(recent).map { openId.login(it) })
        val stepped = attempt { openId.authorization("https://app.example.com/callback", emptySet(), QueryParameters.Empty, StepUp(["urn:mfa", "urn:key"], 5.minutes)) }.getOrNull()!!
        assertEquals(listOf("urn:mfa urn:key", "300"), requestOrNull(GET, stepped.url)!!.query.let { listOf(it["acr_values"], it["max_age"]) })
        assertEquals(300L, stepped.maxAge)
        provider.sign(recent) { put("auth_time", now - 3600) }
        assertEquals(Either.Left(BadIdToken("The user logged in longer ago than the login asked with max_age.")), openId.ended(recent).map { })
        provider.sign(recent)
        assertEquals(Either.Left(BadIdToken("It does not say when the user logged in, and the login asked with max_age.")), openId.ended(recent).map { })
    }

    @Test
    fun `a rule on the claims refuses an ID token and names the claim`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val plain = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        val openId = plain.require("email_verified") { it.emailVerified }
        val login = openId.started()
        provider.sign(login)
        assertEquals("user-1", openId.ended(login).getOrNull()!!.claims.subject)
        provider.sign(login) { put("email_verified", false) }
        assertEquals(Either.Left(BadIdToken("Its claim email_verified is not what is required.")), openId.ended(login).map { })
        // The client that it was made of has no such rule, and both read the provider once.
        assertEquals(true, plain.ended(login).isRight())
        assertEquals(1, provider.asked.count { it.endsWith("openid-configuration") })
    }

    @Test
    fun `what OpenID Connect lets a login ask is said by name and not as text`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        val callback = "https://app.example.com/callback"
        val login = attempt {
            openId.authorization(
                callback, ["email"], prompt = [Prompt.Login, Prompt.Consent], maxAge = 5.minutes, acrValues = ["urn:mfa", "urn:pwd"], loginHint = "ada@example.com",
                idTokenHint = "a.b.c", display = Display.Popup, uiLocales = ["nl", "en"], parameters = ["resource" to "https://api.example.com"],
            )
        }.getOrNull()!!
        val sent = login.url.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=').replace("+", " ").replace("%20", " ") }
        assertEquals(
            ["login consent", "300", "urn%3Amfa urn%3Apwd", "ada%40example.com", "a.b.c", "popup", "nl en", "https%3A%2F%2Fapi.example.com"].map { it.lowercase() },
            ["prompt", "max_age", "acr_values", "login_hint", "id_token_hint", "display", "ui_locales", "resource"].map { sent[it]?.lowercase() },
        )
        assertEquals(300L, login.maxAge)
        assertEquals(true, sent["nonce"] == login.nonce)

        // One way to say each, and a prompt of nothing goes with no other.
        suspend fun refused(block: suspend context(Raise<OAuthProblem>) () -> Authorization) = runCatching { attempt(block) }.exceptionOrNull() is IllegalArgumentException
        assertEquals(true, refused { openId.authorization(callback, emptySet(), ["max_age" to "300"]) })
        assertEquals(true, refused { openId.authorization(callback, loginHint = "a", parameters = ["prompt" to "login"]) })
        assertEquals(true, refused { openId.authorization(callback, prompt = [Prompt.None, Prompt.Login]) })
        assertEquals(true, refused { openId.authorization(callback, acrValues = ["a b"]) })
        assertEquals(true, refused { openId.authorization(callback, maxAge = (-1).minutes) })
        assertEquals(true, "prompt=none" in attempt { openId.authorization(callback, prompt = [Prompt.None]) }.getOrNull()!!.url)
    }

    @Test
    fun `an ID token that the provider encrypted for this client is decrypted and then checked`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val key = DecryptionKey.generate(kid = "enc-1")
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client, idTokens = IdTokenChecks(decryption = key))
        val login = openId.started()
        // The hash of the access token is of the signed token inside.
        provider.sign(login) { put("at_hash", "sda5G2fCr6XjIpiNlGJjjQ") }
        val signed = provider.idToken!!
        provider.idToken = Jwt.encrypt(signed, key.jwk)
        assertEquals("user-1", openId.ended(login).getOrNull()!!.claims.subject)

        // A client that registered a key does not take an ID token that is not encrypted, nor one for another key.
        provider.idToken = signed
        assertEquals(Either.Left(BadIdToken("It is not encrypted, and this client registered a key for its ID tokens.")), openId.ended(login).map { })
        provider.idToken = Jwt.encrypt(signed, DecryptionKey.generate().jwk)
        assertEquals(Either.Left(BadIdToken("The key of this client does not decrypt it.")), openId.ended(login).map { })
        // What is inside is held to everything that a signed token is.
        provider.sign(login, SigningKey.generate(Algorithm.ES256, "k1"))
        provider.idToken = Jwt.encrypt(provider.idToken!!, key.jwk)
        assertEquals(Either.Left(BadIdToken("Its signature is not of a key of the issuer.")), openId.ended(login).map { })

        // And a client without a key says so of an encrypted one.
        val plain = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        val other = plain.started()
        provider.sign(other)
        provider.idToken = Jwt.encrypt(provider.idToken!!, key.jwk)
        assertEquals(Either.Left(BadIdToken("It is encrypted, and this client has no key that decrypts it.")), plain.ended(other).map { })
    }

    @Test
    fun `keys that cannot be used refuse a login with openid and nothing else`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"), """{"issuer":"$ISSUER","authorization_endpoint":"$ISSUER/authorize","token_endpoint":"$ISSUER/token","jwks_uri":"/keys"}""")
        val oauth = http.oauth.OAuthClient(provider.http, ISSUER, client)
        provider.sign(nonce = null)
        val tokens = attempt { oauth.refresh("r") }.getOrNull()!!
        assertEquals("at", tokens.accessToken)
        assertEquals(null, tokens.idToken)
        assertEquals(true, attempt { oauth.authorization("https://app.example.com/callback", ["profile"]) }.isRight())
        assertEquals(Either.Left(BadResponse("The jwks_uri of $ISSUER is no whole URL: `/keys`.")), attempt { oauth.authorization("https://app.example.com/callback", ["openid"]) })
    }

    @Test
    fun `the provider is asked about the user and an answer about another is refused`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        val login = openId.started()
        provider.sign(login) { put("sid", "s-9") }
        val signedIn = openId.ended(login).getOrNull()!!
        assertEquals("s-9", signedIn.sessionId)
        provider.userInfo = Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"sub":"user-1","name":"Ada","extra":1}"""))
        assertEquals(Either.Right(StandardClaims("user-1", name = "Ada")), attempt { openId.userInfo(signedIn) })
        assertEquals(listOf<String?>("Bearer at"), provider.bearers)
        provider.userInfo = Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"sub":"user-2","name":"Eve"}"""))
        assertEquals(Either.Left(BadResponse("The UserInfo endpoint answered about another user (OpenID Connect Core, 5.3.4).")), attempt { openId.userInfo(signedIn) })
        provider.userInfo = Response(Status.Unauthorized)
        assertEquals(Either.Left(http.oauth.OAuthError("invalid_token")), attempt { openId.userInfo(signedIn) })
        provider.userInfo = Response(Status.Ok, ["Content-Type" to "application/jwt"], Content("a.b.c"))
        assertEquals(Either.Left(BadResponse("The signed answer of the UserInfo endpoint is refused: It is not a JWT.")), attempt { openId.userInfo(signedIn) })
        provider.userInfo = Response(Status.Ok, ["Content-Type" to "text/html"], Content("<html>"))
        assertIs<BadResponse>(attempt { openId.userInfo(signedIn) }.leftOrNull())

        // An answer that the provider signs is checked with its keys, and need not say when it expires (OpenID Connect Core, 5.3.2).
        suspend fun signed(key: SigningKey = provider.key, change: JsonObjectBuilder.() -> Unit = {}) {
            val token = Jwt.sign(JsonObject.serializer(), buildJsonObject { put("iss", ISSUER); put("aud", "app"); put("sub", "user-1"); put("name", "Ada"); change() }, key)
            provider.userInfo = Response(Status.Ok, ["Content-Type" to "application/jwt; charset=utf-8"], Content(token))
        }
        signed()
        assertEquals(Either.Right(StandardClaims("user-1", name = "Ada")), attempt { openId.userInfo(signedIn) })
        signed(SigningKey.generate(Algorithm.ES256, "k1"))
        assertEquals(Either.Left(BadResponse("The signed answer of the UserInfo endpoint is refused: Its signature is not of a key of the issuer.")), attempt { openId.userInfo(signedIn) })
        signed { put("aud", "another-app") }
        assertIs<BadResponse>(attempt { openId.userInfo(signedIn) }.leftOrNull())
        signed { put("sub", "user-2") }
        assertEquals(Either.Left(BadResponse("The UserInfo endpoint answered about another user (OpenID Connect Core, 5.3.4).")), attempt { openId.userInfo(signedIn) })
    }

    @Test
    fun `a logout ends the session here and sends the browser to the provider`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val sessions = Sessions<String>(InMemorySessions(Clock.System))
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        val app = routes(openId.logout(sessions, returnTo = "https://app.example.com/") { idToken -> idToken })
        val cookie = sessions.start("a.b.c")
        val out = app(requestOrNull(POST, "/logout", ["Cookie" to "${cookie.name}=${cookie.value}"])!!)
        assertEquals(Status.SeeOther, out.status)
        assertEquals("$ISSUER/logout?tenant=1&client_id=app&id_token_hint=a.b.c&post_logout_redirect_uri=https%3A%2F%2Fapp.example.com%2F", out.headers["Location"])
        assertEquals(null, sessions.read(cookie.value))
        assertEquals(true, "Max-Age=0" in out.headers["Set-Cookie"]!!)
        // A request without the session ends nothing, and is not sent to the provider.
        val none = app(requestOrNull(POST, "/logout")!!)
        assertEquals("/", none.headers["Location"])
        assertEquals(emptyList(), none.headers.all("Set-Cookie"))
    }

    @Test
    fun `a logout ends the session here when the provider cannot be reached`() = runTest {
        val sessions = Sessions<String>(InMemorySessions(Clock.System))
        val openId = OpenIdClient<StandardClaims>(HttpClient { throw IllegalStateException("no connection") }, ISSUER, client)
        val app = routes(openId.logout(sessions) { idToken -> idToken })
        val cookie = sessions.start("a.b.c")
        val out = app(requestOrNull(POST, "/logout", ["Cookie" to "${cookie.name}=${cookie.value}"])!!)
        assertEquals(Status.SeeOther, out.status)
        assertEquals("/", out.headers["Location"])
        assertEquals(null, sessions.read(cookie.value))
        assertEquals(true, "Max-Age=0" in out.headers["Set-Cookie"]!!)
    }

    @Test
    fun `the provider tells of a logout with a token that is checked`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        val ended = mutableListOf<LogoutToken>()
        val app = routes(openId.backChannelLogout { ended += it })
        suspend fun told(): Status = app(requestOrNull(POST, "/backchannel-logout", ["Content-Type" to "application/x-www-form-urlencoded"], Content("logout_token=${provider.idToken}"))!!).status
        val event: JsonObjectBuilder.() -> Unit = { put("sid", "s-9"); put("jti", "j-1"); put("events", buildJsonObject { put("http://schemas.openid.net/event/backchannel-logout", buildJsonObject { }) }) }

        provider.sign(nonce = null, change = event)
        assertEquals(Status.Ok, told())
        assertEquals(listOf(LogoutToken("user-1", "s-9", "j-1")), ended)
        // It is taken once (2.6), unless the application keeps none.
        assertEquals(Status.BadRequest, told())
        val forgetful = routes(openId.backChannelLogout(seen = null) { })
        suspend fun again(): Status = forgetful(requestOrNull(POST, "/backchannel-logout", ["Content-Type" to "application/x-www-form-urlencoded"], Content("logout_token=${provider.idToken}"))!!).status
        assertEquals(listOf(Status.Ok, Status.Ok), listOf(again(), again()))
        // An ID token is no logout token, nor is one with a nonce, of another key, or that names nobody.
        provider.sign(nonce = "n")
        assertEquals(Status.BadRequest, told())
        provider.sign(nonce = null) { event(); put("jti", "j-2"); put("nonce", "n") }
        assertEquals(Status.BadRequest, told())
        // Not as `null` either: the member is not there (2.4).
        provider.sign(nonce = null) { event(); put("jti", "j-3"); put("nonce", null as String?) }
        assertEquals(Status.BadRequest, told())
        // For this client and one that it does not trust: as an ID token (2.6, 4).
        provider.sign(nonce = null) { event(); put("jti", "j-4"); putJsonArray("aud") { add(JsonPrimitiveOf("app")); add(JsonPrimitiveOf("other")) } }
        assertEquals(Status.BadRequest, told())

        // A token is remembered for as long as it is read: with a leeway of five minutes, two minutes after it expired as well.
        val now = Clock.System.now()
        val late = Now(now)
        val patient = OpenIdClient<StandardClaims>(provider.http, ISSUER, client, idTokens = IdTokenChecks(leeway = 5.minutes, clock = late))
        val slow = routes(patient.backChannelLogout { })
        provider.sign(nonce = null) { event(); put("jti", "j-6") }
        suspend fun toldSlow(): Status = slow(requestOrNull(POST, "/backchannel-logout", ["Content-Type" to "application/x-www-form-urlencoded"], Content("logout_token=${provider.idToken}"))!!).status
        assertEquals(Status.Ok, toldSlow())
        late.instant = now + 7.minutes
        assertEquals(Status.BadRequest, toldSlow())

        // A logout that fails is told again, and that one is taken (2.8): the sessions were not ended.
        var fails = true
        val flaky = routes(openId.backChannelLogout { if (fails) error("The store is away.") else ended += it })
        suspend fun retried(): Status = try {
            flaky(requestOrNull(POST, "/backchannel-logout", ["Content-Type" to "application/x-www-form-urlencoded"], Content("logout_token=${provider.idToken}"))!!).status
        } catch (_: IllegalStateException) {
            Status.InternalServerError
        }
        provider.sign(nonce = null) { event(); put("jti", "j-5") }
        assertEquals(Status.InternalServerError, retried())
        fails = false
        assertEquals(listOf(Status.Ok, Status.BadRequest), listOf(retried(), retried()))
        assertEquals("j-5", ended.last().id)
        provider.sign(nonce = null, key = SigningKey.generate(Algorithm.ES256, "k1"), change = event)
        assertEquals(Status.BadRequest, told())
        provider.sign(nonce = null) { event(); put("sub", null as String?); put("sid", null as String?) }
        assertEquals(Status.BadRequest, told())
        // Each has a `jti` and says when it was issued (2.4).
        provider.sign(nonce = null) { event(); put("jti", null as String?) }
        assertEquals(Status.BadRequest, told())
        provider.sign(nonce = null) { event(); put("iat", null as Long?) }
        assertEquals(Status.BadRequest, told())
        assertEquals(listOf("j-1", "j-5"), ended.map { it.id })
    }

    @Test
    fun `a logout that the provider tells of ends the sessions that it names`() = runTest {
        val provider = Provider(SigningKey.generate(Algorithm.ES256, "k1"))
        val store = InMemorySessions<String>(Clock.System)
        val sessions = Sessions(store)
        val openId = OpenIdClient<StandardClaims>(provider.http, ISSUER, client)
        val login = OAuthLogin(openId, "https://app.example.com/callback", sessions)
        val app = routes(login.start(), login.callback { signedIn -> signedIn.subject }, openId.backChannelLogout(sessions))
        fun cookies(response: Response) = response.headers.all("Set-Cookie").filter { "Max-Age=0;" !in it }.joinToString("; ") { it.substringBefore(';') }
        // A browser logs in, and has the cookie of a session that the provider knows as `sid`.
        suspend fun loggedIn(sid: String?, user: String = "user-1"): String {
            val start = app(requestOrNull(GET, "/login")!!)
            val sent = requestOrNull(GET, start.headers["Location"]!!)!!
            provider.sign(sent.query["nonce"]) { put("sub", user); put("sid", sid) }
            return cookies(app(requestOrNull(GET, "/callback?code=c&state=${sent.query["state"]}", ["Cookie" to cookies(start)])!!)).substringAfter("session=")
        }
        var told = 0
        suspend fun told(change: JsonObjectBuilder.() -> Unit): Response {
            provider.sign(nonce = null) { put("jti", "j-${told++}"); put("events", buildJsonObject { put("http://schemas.openid.net/event/backchannel-logout", buildJsonObject { }) }); change() }
            return app(requestOrNull(POST, "/backchannel-logout", ["Content-Type" to "application/x-www-form-urlencoded"], Content("logout_token=${provider.idToken}"))!!)
        }
        val phone = loggedIn("s-1")
        val laptop = loggedIn("s-2")
        val other = loggedIn("s-3", user = "user-2")
        // One session of the user, by its `sid`: the others live on.
        val answer = told { put("sid", "s-1") }
        assertEquals(Status.Ok, answer.status)
        assertEquals("no-store", answer.headers["Cache-Control"])
        assertEquals(listOf(null, "user-1", "user-2"), listOf(sessions.read(phone), sessions.read(laptop), sessions.read(other)))
        // All of the user, when the token names no session.
        val tablet = loggedIn(null)
        assertEquals(Status.Ok, told { put("sid", null as String?) }.status)
        assertEquals(listOf(null, null, "user-2"), listOf(sessions.read(laptop), sessions.read(tablet), sessions.read(other)))
        assertEquals(1, store.size())
        // A session that this server started by hand, with the same subject of another issuer, is not of this provider.
        val elsewhere = sessions.start("user-2", owner = http.oauth.SessionOwner("https://other.example.com", "user-2")).value
        told { put("sub", "user-2"); put("sid", null as String?) }
        assertEquals(listOf(null, "user-2"), listOf(sessions.read(other), sessions.read(elsewhere)))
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
