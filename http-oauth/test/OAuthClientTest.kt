package http.oauth

import arrow.core.Either
import arrow.core.raise.either
import http.PlainHttpHosts
import http.Method
import http.Authentication
import http.Content
import http.Endpoint
import http.HttpClient
import http.Method.GET
import http.Method.POST
import http.Request
import http.Response
import http.Security
import http.Status
import http.target
import http.client
import http.clientCredentials
import http.decodeToString
import http.json
import http.ok
import http.requestOrNull
import http.routes
import http.secured
import http.server
import http.text
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

class OAuthClientTest {
    private val issuer = Issuer()
    private val http = HttpClient(issuer.handler)
    private val authorize = "https://id.example.com/authorize"
    private val app = OAuthClient(http, ClientAuthentication.Basic("app", "s3cr:t %"), authorizationUrl = authorize, issuer = "https://id.example.com")

    // ---- Client credentials (RFC 6749, 4.4)

    @Test
    fun `a client gets a token for itself and calls an API with it`() = runTest {
        val tokens = attempt { app.clientCredentials(["users:read", "users:write"]) }.getOrNull()!!
        assertEquals(Tokens("access-of-app", "Bearer", 3600, scope = "users:read users:write"), tokens)
        assertEquals(setOf("users:read", "users:write"), tokens.scopes)

        // The API lets in what the issuer gave.
        val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
        val me = Endpoint(GET, "me", ok(json<String>())).secured(oauth, "users:read")
        val api = routes(me.server(Authentication(oauth, granted = { setOf("users:read") }) { token -> token }) { token -> "called with $token" })
        assertEquals(Either.Right("called with access-of-app"), either<Nothing, String> { me.client(HttpClient(api)) { tokens.accessToken }() })
    }

    @Test
    fun `the request is the form of the standard with the client in Basic`() = runTest {
        attempt { app.clientCredentials(["a", "b"]) }
        val request = issuer.seen.single()
        assertEquals(POST, request.method)
        assertEquals(listOf("token"), request.path)
        // `app:s3cr%3At+%25`: the secret is form-encoded before base64 (RFC 6749, 2.3.1).
        assertEquals("Basic YXBwOnMzY3IlM0F0KyUyNQ==", request.headers["Authorization"])
        assertEquals("application/x-www-form-urlencoded", request.headers["Content-Type"])
        assertEquals("application/json", request.headers["Accept"])
        assertEquals("grant_type=client_credentials&scope=a+b", request.body.decodeToString())
    }

    @Test
    fun `a client authenticates in the form when it is told to`() = runTest {
        val post = OAuthClient(http, ClientAuthentication.Post("app", "s3cr:t %"))
        assertEquals("access-of-app", attempt { post.clientCredentials() }.getOrNull()?.accessToken)
        val request = issuer.seen.single()
        assertEquals(null, request.headers["Authorization"])
        assertEquals("grant_type=client_credentials&client_id=app&client_secret=s3cr%3At+%25", request.body.decodeToString())
    }

    @Test
    fun `a client without a secret cannot ask a token for itself`() = runTest {
        val device = OAuthClient(http, ClientAuthentication.Public("device"))
        assertFailsWith<IllegalArgumentException> { attempt { device.clientCredentials() } }
        assertEquals(emptyList(), issuer.seen)
    }

    // ---- A token request that fails (RFC 6749, 5.2)

    @Test
    fun `a refusal of the issuer is raised as it said it`() = runTest {
        assertEquals(Either.Left(OAuthError("invalid_scope", "root is not for clients")), attempt { app.clientCredentials(["root"]) })
        // A client that is not known is told so with a 401.
        val stranger = OAuthClient(http, ClientAuthentication.Basic("app", "guess"))
        assertEquals(Either.Left(OAuthError("invalid_client")), attempt { stranger.clientCredentials() })
        assertEquals(Either.Left(OAuthError("invalid_grant", "the refresh token is not known")), attempt { app.refresh("stolen") })
    }

    @Test
    fun `an answer that is not of the standard is a bad response`() = runTest {
        val answers = listOf(
            Response(Status.InternalServerError) to "The response has the undeclared status 500",
            Response(Status.Ok, ["Content-Type" to "text/html"], Content("<html>")) to "The answer of the token endpoint is not the JSON of a token (RFC 6749, 5.1).",
            Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"token_type":"Bearer"}""")) to "The answer of the token endpoint has no access_token (RFC 6749, 5.1).",
            Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"access_token":"","token_type":"Bearer"}""")) to "The answer of the token endpoint has no access_token (RFC 6749, 5.1).",
            Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"access_token":"a"}""")) to "The answer of the token endpoint has no token_type (RFC 6749, 5.1).",
            Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"access_token":"a","token_type":"Bearer","expires_in":"soon"}""")) to "The answer of the token endpoint is not the JSON of a token (RFC 6749, 5.1).",
            Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"access_token":"a","token_type":"mac"}""")) to "The token type is mac, and Bearer is expected.",
        )
        for ((answer, said) in answers) {
            val problem = attempt { OAuthClient(HttpClient { answer }, ClientAuthentication.Basic("app", "s")).clientCredentials() }.leftOrNull()
            assertEquals(true, problem is BadResponse && problem.reason.startsWith(said), "$said: $problem")
        }
    }

    @Test
    fun `an answer that cannot be read does not show its tokens`() = runTest {
        // The decoder quotes what it could not read.
        val answer = Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"access_token":"SECRETTOKEN","token_type":"Bearer","refresh_token":"SECRETREFRESH","scope":{"a":1}}"""))
        val tokens = OAuthClient(HttpClient { answer }, ClientAuthentication.Basic("app", "s")).clientCredentialsTokens()
        val thrown = assertFailsWith<OAuthException> { tokens.tokenOrThrow() }
        assertEquals("No access token: BadResponse(reason=The answer of the token endpoint is not the JSON of a token (RFC 6749, 5.1).)", thrown.message)
    }

    @Test
    fun `a login that asks for openid has a nonce and another has none`() = runTest {
        val client = OAuthClient(HttpClient { Response(Status.NotFound) }, ClientAuthentication.Basic("app", "s"), authorizationUrl = "https://id.example.com/authorize", issuer = "https://id.example.com", jwksUrl = "https://id.example.com/keys")
        val plain = client.started("https://app.example.com/callback", ["profile"])
        assertEquals(null, plain.nonce)
        assertEquals(false, "nonce=" in plain.url)
        val openId = client.started("https://app.example.com/callback", ["openid", "profile"])
        assertEquals(43, openId.nonce!!.length)
        assertEquals(true, "&nonce=${openId.nonce}" in openId.url)
        assertEquals(false, openId.nonce == client.started("https://app.example.com/callback", ["openid"]).nonce)
        // A client without keys could not check the ID token, so it does not ask for one.
        val keyless = OAuthClient(HttpClient { Response(Status.NotFound) }, ClientAuthentication.Basic("app", "s"), authorizationUrl = "https://id.example.com/authorize")
        assertFailsWith<IllegalStateException> { keyless.started("https://app.example.com/callback", ["openid"]) }
        // The login writes it, so a caller does not.
        try {
            attempt { client.authorization("https://app.example.com/callback", ["openid"], ["nonce" to "mine"]) }
            error("A nonce of the caller was taken.")
        } catch (e: IllegalArgumentException) {
            assertEquals("The parameters [nonce] are written by the login itself.", e.message)
        }
    }

    @Test
    fun `the token endpoint is asked where it is written`() = runTest {
        var asked: String? = null
        val http = HttpClient { request -> asked = request.target(); Response(Status.Ok, ["Content-Type" to "application/json"], Content("""{"access_token":"a","token_type":"Bearer"}""")) }
        for (url in ["https://id.example.com/oauth/token/", "https://id.example.com/a%2Fb/token", "https://id.example.com/token?tenant=1", "https://id.example.com/"]) {
            attempt { OAuthClient(http, ClientAuthentication.Basic("app", "s"), tokenUrl = url).clientCredentials() }
            assertEquals(url.removePrefix("https://id.example.com"), asked)
        }
    }

    @Test
    fun `a redirect of the token endpoint is refused and not followed`() = runTest {
        var requests = 0
        val http = HttpClient { requests++; Response(Status(307), ["Location" to "https://evil.example.com/token"]) }
        val told = attempt { OAuthClient(http, ClientAuthentication.Basic("app", "s"), tokenUrl = "https://id.example.com/token").clientCredentials() }
        assertEquals(Either.Left(BadResponse("The token endpoint answered a redirect (307), and a request to it is sent to no other place than the one it was given (RFC 6749, 3.2).")), told)
        assertEquals(1, requests)
    }

    @Test
    fun `a token endpoint that is served says that its answer is kept nowhere`() = runTest {
        val served = routes(tokenEndpoint().server(Authentication(clientBasic) { it }) { _, _ -> Tokens("a", "Bearer") })
        val answer = served(Request(Method.POST, listOf("token"), headers = ["Content-Type" to "application/x-www-form-urlencoded"], body = Content("grant_type=client_credentials")))
        // RFC 6749, 5.1.
        assertEquals(listOf(Status.Ok, "no-store", "no-cache"), listOf(answer.status, answer.headers["Cache-Control"], answer.headers["Pragma"]))
    }

    @Test
    fun `what issuers answer besides the standard is read as what they mean`() = runTest {
        fun client(status: Status, body: String) = OAuthClient(HttpClient { Response(status, ["Content-Type" to "application/json"], Content(body)) }, ClientAuthentication.Basic("app", "s"))
        // `expires_in` in a string, and with a fraction; `scope` as a list (Twitch).
        assertEquals(Either.Right(Tokens("a", "bearer", 3600, scope = "a b")), attempt { client(Status.Ok, """{"access_token":"a","token_type":"bearer","expires_in":"3600","scope":["a","b"]}""").clientCredentials() })
        assertEquals(Either.Right(Tokens("a", "Bearer", 3599)), attempt { client(Status.Ok, """{"access_token":"a","token_type":"Bearer","expires_in":3599.9}""").clientCredentials() })
        // A life of less than nothing is a token that is over, and not one that lives for ever (RFC 6749, 5.1).
        assertEquals(Either.Right(Tokens("a", "Bearer", 0)), attempt { client(Status.Ok, """{"access_token":"a","token_type":"Bearer","expires_in":-5}""").clientCredentials() })
        assertEquals(Either.Right(Tokens("a", "Bearer", 0)), attempt { client(Status.Ok, """{"access_token":"a","token_type":"Bearer","expires_in":0}""").clientCredentials() })
        // GitHub answers a refusal with a 200, and others with a 403.
        assertEquals(Either.Left(OAuthError("invalid_grant", "The code is over.")), attempt { client(Status.Ok, """{"error":"invalid_grant","error_description":"The code is over."}""").clientCredentials() })
        assertEquals(Either.Left(OAuthError("unauthorized_client")), attempt { client(Status.Forbidden, """{"error":"unauthorized_client"}""").clientCredentials() })
    }

    @Test
    fun `a login writes its own parameters once and its scopes as words`() = runTest {
        for (name in listOf("state", "code_challenge_method", "redirect_uri", "scope")) {
            assertFailsWith<IllegalArgumentException>(name) { app.started(redirect, parameters = [name to "x"]) }
        }
        for (scope in listOf("a b", "")) assertFailsWith<IllegalArgumentException> { app.started(redirect, setOf(scope)) }
        assertEquals("consent", query(app.started(redirect, parameters = ["prompt" to "consent"]).url).query["prompt"])
    }

    @Test
    fun `a secret is sent over TLS or to this machine only`() {
        val client = ClientAuthentication.Basic("app", "s")
        for (url in listOf("http://id.example.com/token", "http://localhost.evil.example.com/token", "ftp://id.example.com/token", "https://id.example.com/token#x")) {
            assertFailsWith<IllegalArgumentException>(url) { OAuthClient(http, client, tokenUrl = url) }
        }
        for (url in listOf("http://id.example.com/authorize", "javascript:alert(1)", "/authorize", "https://id.example.com/authorize#x")) {
            assertFailsWith<IllegalArgumentException>(url) { OAuthClient(http, client, authorizationUrl = url) }
        }
        for (url in listOf("https://id.example.com/token", "HTTPS://id.example.com/token", "http://localhost:8080/token", "http://127.0.0.1/token", "http://[::1]:9/token")) {
            OAuthClient(http, client, tokenUrl = url, authorizationUrl = url)
        }
        // A host that is said by name is one more, and no other: not a host that begins with it, nor one that has it as a user.
        for (url in listOf("http://keycloak:8080/realms/dev/token", "http://KeyCloak/token", "http://id.test/token")) {
            OAuthClient(http, client, tokenUrl = url, authorizationUrl = url, plainHttp = ["keycloak", "ID.test"])
        }
        for (url in listOf("http://keycloak.evil.example.com/token", "http://keycloak@evil.example.com/token", "http://evil.example.com/keycloak", "http://id.example.com/token")) {
            assertFailsWith<IllegalArgumentException>(url) { OAuthClient(http, client, tokenUrl = url, plainHttp = ["keycloak"]) }
        }
        for (host in listOf("http://keycloak", "keycloak:8080", "keycloak/realms", "")) assertFailsWith<IllegalArgumentException>(host) { PlainHttpHosts.of(host) }
    }

    @Test
    fun `a login is ended by the client that started it`() = runTest {
        val login = app.started(redirect)
        val callback = Callback(code = issuer.login(query(login.url).query["code_challenge"]!!, redirect), state = login.state)
        val other = OAuthClient(http, ClientAuthentication.Public("device"), authorizationUrl = authorize, issuer = "https://id.example.com")
        val elsewhere = OAuthClient(http, ClientAuthentication.Basic("app", "s3cr:t %"), authorizationUrl = authorize, issuer = "https://other.example.com")
        val before = issuer.asked
        for (client in listOf(other, elsewhere)) {
            assertEquals(Either.Left(BadCallback("The login was started by another client.")), attempt { client.exchange(login, callback) }.map { })
        }
        assertEquals(before, issuer.asked)
        // A client that knows no issuer believes no redirect that names one (RFC 9207, 2.4).
        val nameless = OAuthClient(http, ClientAuthentication.Basic("app", "s3cr:t %"), authorizationUrl = authorize)
        val theirs = nameless.started(redirect)
        assertEquals(
            Either.Left(BadCallback("The issuer is https://evil.example.com, and null is expected.")),
            attempt { nameless.exchange(theirs, Callback(code = "c", state = theirs.state, issuer = "https://evil.example.com")) }.map { },
        )
    }

    @Test
    fun `members that the client does not know are ignored`() = runTest {
        val answer = Response(Status.Ok, ["Content-Type" to "application/json;charset=UTF-8"], Content("""{"access_token":"a","token_type":"bearer","not-before-policy":0,"session_state":"x"}"""))
        assertEquals(Either.Right(Tokens("a", "bearer")), attempt { OAuthClient(HttpClient { answer }, ClientAuthentication.Basic("app", "s")).clientCredentials() })
    }

    // ---- Authorization code with PKCE (RFC 6749, 4.1; RFC 7636)

    private val redirect = "https://app.example.com/callback"

    private fun query(url: String): Request = requestOrNull(GET, url.substringAfter("https://id.example.com"))!!

    @Test
    fun `a login is started with state and a challenge and ended with the code`() = runTest {
        val login = OAuthClient(http, ClientAuthentication.Basic("app", "s3cr:t %"), authorizationUrl = "$authorize?tenant=a b", issuer = "https://id.example.com")
            .started(redirect, ["email", "profile"], ["prompt" to "login"])
        val sent = query(login.url)
        assertEquals(listOf("authorize"), sent.path)
        assertEquals(
            listOf("tenant" to "a b", "response_type" to "code", "client_id" to "app", "redirect_uri" to redirect, "state" to login.state,
                "code_challenge" to challenge(login.codeVerifier), "code_challenge_method" to "S256", "scope" to "email profile", "prompt" to "login"),
            buildList { sent.query.forEach { name, value -> add(name to value) } },
        )
        assertEquals(43, login.state.length)
        assertEquals(43, login.codeVerifier.length)

        // The user logs in, and the issuer sends the browser back with a code.
        val code = issuer.login(sent.query["code_challenge"]!!, sent.query["redirect_uri"]!!, setOf("email", "profile"))
        val tokens = attempt { app.exchange(login, Callback(code, login.state, issuer = "https://id.example.com")) }
        // The issuer answers an ID token, and this client has no keys to check it with: it is not given.
        assertEquals(Either.Right(Tokens("access-of-user", "bearer", 300, "refresh-0", "email profile")), tokens)
        assertEquals(
            TokenRequest("authorization_code", code = code, redirectUri = redirect, codeVerifier = login.codeVerifier),
            issuer.asked.single().second,
        )

        // The code was for one use.
        assertEquals(Either.Left(OAuthError("invalid_grant", "the code is not known")), attempt { app.exchange(login, Callback(code, login.state)) })
    }

    @Test
    fun `each login has its own state and verifier`() = runTest {
        val first = app.started(redirect)
        val second = app.started(redirect)
        assertNotEquals(first.state, second.state)
        assertNotEquals(first.codeVerifier, second.codeVerifier)
        assertNotEquals(first.state, first.codeVerifier)
    }

    @Test
    fun `the challenge is the one of the standard`() = runTest {
        // RFC 7636, appendix B.
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test
    fun `a client without a secret says its id and is held by the verifier`() = runTest {
        val device = OAuthClient(http, ClientAuthentication.Public("device"), authorizationUrl = authorize)
        val login = device.started("http://127.0.0.1:7777/callback")
        val code = issuer.login(challenge(login.codeVerifier), login.redirectUri)
        assertEquals("access-of-user", attempt { device.exchange(login, Callback(code, login.state)) }.getOrNull()?.accessToken)
        val [basic, request] = issuer.asked.single()
        assertEquals(null, basic)
        assertEquals("device", request.clientId)

        // Another verifier than the one of the challenge: the code is of no use to who took it.
        val stolen = issuer.login(challenge(login.codeVerifier), login.redirectUri)
        val thief = login.copy(codeVerifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
        assertEquals(Either.Left(OAuthError("invalid_grant", "the verifier is not the one of the challenge")), attempt { device.exchange(thief, Callback(stolen, login.state)) })
    }

    @Test
    fun `a redirect that is not the answer to this login asks the issuer nothing`() = runTest {
        val login = app.started(redirect)
        val callbacks = listOf(
            // The state of another login, or none: it was not made for this user (RFC 6749, 10.12).
            Callback("code", "another") to BadCallback("The state is not the one of this login."),
            Callback("code") to BadCallback("The state is not the one of this login."),
            // An error is believed only with the state as well.
            Callback(error = "access_denied", state = "another") to BadCallback("The state is not the one of this login."),
            // Another issuer answered (RFC 9207, 2.4).
            Callback("code", login.state, issuer = "https://evil.example.com") to BadCallback("The issuer is https://evil.example.com, and https://id.example.com is expected."),
            // The user said no, or the issuer did (RFC 6749, 4.1.2.1).
            Callback(state = login.state, error = "access_denied", errorDescription = "The user said no") to OAuthError("access_denied", "The user said no"),
            Callback(state = login.state) to BadCallback("It has no code and no error."),
        )
        // An issuer that says who it is in every redirect did not send one that does not say (RFC 9207, 2.4).
        val strict = OAuthClient(http, ClientAuthentication.Basic("app", "s3cr:t %"), authorizationUrl = authorize, issuer = "https://id.example.com", issuerInRedirect = true)
        assertEquals(Either.Left(BadCallback("The issuer is null, and https://id.example.com is expected.")), attempt { strict.exchange(login, Callback("code", login.state)) })
        for ((callback, problem) in callbacks) assertEquals(Either.Left(problem), attempt { app.exchange(login, callback) }, "$callback")
        assertEquals(emptyList(), issuer.seen)
    }

    @Test
    fun `the callback is read from the query of the redirect`() = runTest {
        val landing = Endpoint(GET, "callback", ok(text())) { callback }
        val read = mutableListOf<Callback>()
        val pages = routes(landing.server { read += it; "ok" })
        assertEquals(Status.Ok, pages(requestOrNull(GET, "/callback?code=c%2F1&state=s&iss=https%3A%2F%2Fid.example.com")!!).status)
        assertEquals(Status.Ok, pages(requestOrNull(GET, "/callback?error=access_denied&error_description=no+thanks&error_uri=https%3A%2F%2Fid.example.com%2Fwhy&state=s")!!).status)
        assertEquals(
            listOf(
                Callback("c/1", "s", issuer = "https://id.example.com"),
                Callback(state = "s", error = "access_denied", errorDescription = "no thanks", errorUri = "https://id.example.com/why"),
            ),
            read,
        )
    }

    // ---- Refresh (RFC 6749, 6)

    @Test
    fun `a refresh token is changed for new tokens`() = runTest {
        val first = attempt { app.refresh("refresh-0", ["profile"]) }
        assertEquals(Either.Right(Tokens("access-of-user-1", "Bearer", 300, "refresh-1")), first)
        assertEquals(TokenRequest("refresh_token", refreshToken = "refresh-0", scopes = setOf("profile")), issuer.asked.single().second)
        // The issuer rotated it: the old one is over.
        assertEquals(Either.Left(OAuthError("invalid_grant", "the refresh token is not known")), attempt { app.refresh("refresh-0") })
        assertEquals("access-of-user-2", attempt { app.refresh("refresh-1") }.getOrNull()?.accessToken)
    }

    // ---- What is logged

    @Test
    fun `the text of a value shows no credential`() = runTest {
        val login = app.started(redirect)
        val texts = listOf(
            Tokens("ACCESS", "Bearer", 60, "REFRESH", "a", "IDTOKEN").toString(),
            TokenRequest("authorization_code", "CODE", redirect, "VERIFIER", "REFRESH", clientId = "app", clientSecret = "SECRET").toString(),
            ClientAuthentication.Basic("app", "SECRET").toString(),
            ClientAuthentication.Post("app", "SECRET").toString(),
            OAuthClient(http, ClientAuthentication.Basic("app", "SECRET")).toString(),
            Callback("CODE", "s").toString(),
            login.toString(),
        )
        for (text in texts) for (secret in listOf("ACCESS", "REFRESH", "IDTOKEN", "CODE", "VERIFIER", "SECRET", login.state, login.codeVerifier)) {
            assertEquals(false, secret in text, text)
        }
    }
}
