package http.oauth

import arrow.core.Either
import arrow.core.raise.either
import http.Content
import http.HttpClient
import http.Method.GET
import http.Request
import http.Response
import http.Status
import http.decodeToString
import http.requestOrNull
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.KeySource
import io.github.nomisrev.jwt.SigningKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/** `private_key_jwt` (RFC 7523), revocation (RFC 7009) and the device grant (RFC 8628). */
class GrantsTest {
    private val basic = ClientAuthentication.Basic("app", "secret")
    private val token = """{"access_token":"a","token_type":"Bearer"}"""

    private fun json(text: String, status: Status = Status.Ok) = Response(status, ["Content-Type" to "application/json"], Content(text))

    /** An issuer that keeps what it was sent, and answers what [answer] says to each form in turn. */
    private class Asked(val answer: (Map<String, String>) -> Response) {
        val forms = mutableListOf<Map<String, String>>()
        val authorizations = mutableListOf<String?>()
        val urls = mutableListOf<String>()
        // Every `resource` of a form, which may have several.
        val resources = mutableListOf<List<String>>()
        val http = HttpClient { request: Request ->
            // A form is a query in a body.
            val query = requestOrNull(GET, "/?" + request.body.decodeToString())!!.query
            val form = (0 until query.size).associate { query.name(it) to query.value(it) }
            forms += form
            resources += query.all("resource")
            authorizations += request.headers["Authorization"]
            urls += "${request.origin}/${request.path.joinToString("/")}"
            answer(form)
        }
    }

    @Test
    fun `a client with a key signs a token of a minute for the token endpoint`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, "k1")
        val issuer = Asked { json(token) }
        val client = OAuthClient(issuer.http, ClientAuthentication.PrivateKeyJwt("app", key), tokenUrl = "https://id.example.com/token")
        assertEquals(Either.Right(Tokens("a", "Bearer")), attempt { client.clientCredentials() })
        attempt { client.clientCredentials() }

        val form = issuer.forms[0]
        assertEquals(setOf("grant_type", "client_id", "client_assertion_type", "client_assertion"), form.keys)
        assertEquals("urn:ietf:params:oauth:client-assertion-type:jwt-bearer", form["client_assertion_type"])
        assertEquals(listOf<String?>(null, null), issuer.authorizations)
        val verifier = Jwt.verifier<JsonObject>(KeySource(key.verifyingKey), issuers = setOf("app"), audiences = setOf("https://id.example.com/token"))
        val claims = either<JwtProblem, JsonObject> { verifier.verify(form.getValue("client_assertion")) }.getOrNull()!!
        assertEquals("app", claims.getValue("sub").jsonPrimitive.content)
        assertEquals(60, claims.getValue("exp").jsonPrimitive.long - claims.getValue("iat").jsonPrimitive.long)
        // For one use: the next request has another.
        val next = either<JwtProblem, JsonObject> { verifier.verify(issuer.forms[1].getValue("client_assertion")) }.getOrNull()!!
        assertNotEquals(claims.getValue("jti"), next.getValue("jti"))
    }

    @Test
    fun `a client signs a token with its secret and does not send the secret`() = runTest {
        val secret = "a-secret-of-thirty-two-bytes-long!"
        val issuer = Asked { json(token) }
        val client = OAuthClient(issuer.http, ClientAuthentication.SecretJwt("app", secret), tokenUrl = "https://id.example.com/token")
        assertEquals(Either.Right(Tokens("a", "Bearer")), attempt { client.clientCredentials() })
        val form = issuer.forms[0]
        assertEquals(setOf("grant_type", "client_id", "client_assertion_type", "client_assertion"), form.keys)
        assertEquals(listOf<String?>(null), issuer.authorizations)
        val verifier = Jwt.verifier<JsonObject>(KeySource(io.github.nomisrev.jwt.Key.secret(Algorithm.HS256, secret.encodeToByteArray())), issuers = setOf("app"), audiences = setOf("https://id.example.com/token"))
        val claims = either<JwtProblem, JsonObject> { verifier.verify(form.getValue("client_assertion")) }.getOrNull()!!
        assertEquals("app", claims.getValue("sub").jsonPrimitive.content)
        assertEquals(false, secret in client.toString() + ClientAuthentication.SecretJwt("app", secret))
        // A secret that is shorter than the hash signs nothing (RFC 7518, 3.2).
        assertEquals(true, runCatching { ClientAuthentication.SecretJwt("app", "short") }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `a client with a key says whom its token is for or the token endpoint does`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, "k1")
        val issuer = Asked { json(token) }
        val named = OAuthClient(issuer.http, ClientAuthentication.PrivateKeyJwt("app", key, audience = "https://id.example.com/"), tokenUrl = "token")
        attempt { named.clientCredentials() }
        val verifier = Jwt.verifier<JsonObject>(KeySource(key.verifyingKey), audiences = setOf("https://id.example.com/"))
        assertEquals(true, either<JwtProblem, JsonObject> { verifier.verify(issuer.forms[0].getValue("client_assertion")) }.isRight())

        // A path is no name of an issuer, and a secret is no private key.
        assertFailsWith<IllegalArgumentException> { OAuthClient(issuer.http, ClientAuthentication.PrivateKeyJwt("app", key), tokenUrl = "token") }
        assertFailsWith<IllegalArgumentException> { ClientAuthentication.PrivateKeyJwt("app", SigningKey.secret(Algorithm.HS256, ByteArray(32) { 1 })) }

        // An issuer that does not take it is not asked with it.
        val metadata = IssuerMetadata("https://id.example.com", tokenEndpoint = "https://id.example.com/token")
        assertEquals(
            Either.Left(BadResponse("https://id.example.com takes [client_secret_basic] of a client, and not private_key_jwt.")),
            attempt { OAuthClient(issuer.http, ClientAuthentication.PrivateKeyJwt("app", key), metadata); Unit },
        )
    }

    @Test
    fun `a token is revoked where the issuer says and a refusal is told`() = runTest {
        val issuer = Asked { form -> if (form["token"] == "saml") json("""{"error":"unsupported_token_type"}""", Status.BadRequest) else Response(Status.Ok) }
        val metadata = IssuerMetadata("https://id.example.com", tokenEndpoint = "https://id.example.com/token", revocationEndpoint = "https://id.example.com/revoke")
        val client = attempt { OAuthClient(issuer.http, basic, metadata) }.getOrNull()!!
        assertEquals(Either.Right(Unit), attempt { client.revoke("r-1", hint = "refresh_token") })
        assertEquals(mapOf("token" to "r-1", "token_type_hint" to "refresh_token"), issuer.forms[0])
        assertEquals("https://id.example.com/revoke", issuer.urls[0])
        assertEquals("Basic YXBwOnNlY3JldA==", issuer.authorizations[0])
        assertEquals(Either.Left(OAuthError("unsupported_token_type")), attempt { client.revoke("saml") })

        // A client that authenticates in the form does so here too.
        val post = OAuthClient(issuer.http, ClientAuthentication.Post("app", "secret"), revocationUrl = "https://id.example.com/revoke")
        attempt { post.revoke("a-1") }
        assertEquals(mapOf("token" to "a-1", "client_id" to "app", "client_secret" to "secret"), issuer.forms.last())

        // An issuer that is away has revoked nothing.
        val away = OAuthClient(HttpClient { Response(Status.ServiceUnavailable) }, basic, revocationUrl = "https://id.example.com/revoke")
        assertEquals(true, attempt { away.revoke("a-1") }.leftOrNull() is BadResponse)
        // And one without the endpoint is not asked.
        assertFailsWith<IllegalStateException> { attempt { OAuthClient(issuer.http, basic).revoke("a-1") } }
        assertFailsWith<IllegalArgumentException> { OAuthClient(issuer.http, basic, revocationUrl = "http://id.example.com/revoke") }
    }

    @Test
    fun `a token is in use when the issuer says so and for whom it says`() = runTest {
        val now = Clock.System.now().epochSeconds
        val issuer = Asked { form ->
            when (form["token"]) {
                "good" -> json("""{"active":true,"scope":"read write","client_id":"web","sub":"joe","username":"Joe","aud":["https://api.example.com","other"],"iss":"https://id.example.com","exp":${now + 60},"tenant":"a"}""")
                "bare" -> json("""{"active":true}""")
                "nobody" -> json("""{"active":true,"aud":[]}""")
                "odd" -> json("""{"active":true,"aud":7}""")
                "old" -> json("""{"active":true,"exp":${now - 600}}""")
                "early" -> json("""{"active":true,"nbf":${now + 600}}""")
                "foreign" -> json("""{"active":true,"iss":"https://evil.example.com"}""")
                "text" -> json("""{"active":"true"}""")
                "none" -> json("""{"scope":"read"}""")
                "refused" -> json("""{"error":"invalid_client"}""", Status.Unauthorized)
                else -> json("""{"active":false}""")
            }
        }
        val metadata = IssuerMetadata("https://id.example.com", tokenEndpoint = "https://id.example.com/token", introspectionEndpoint = "https://id.example.com/introspect")
        val api = attempt { OAuthClient(issuer.http, basic, metadata) }.getOrNull()!!
        val good = attempt { api.introspect("good", hint = "access_token") }.getOrNull()!!
        assertEquals(mapOf("token" to "good", "token_type_hint" to "access_token"), issuer.forms[0])
        assertEquals("https://id.example.com/introspect", issuer.urls[0])
        assertEquals("Basic YXBwOnNlY3JldA==", issuer.authorizations[0])
        assertEquals(setOf("read", "write"), good.scopes)
        assertEquals(listOf("web", "joe", "Joe", "https://id.example.com"), listOf(good.clientId, good.subject, good.username, good.issuer))
        assertEquals(setOf("https://api.example.com", "other"), good.audiences)
        assertEquals(now + 60, good.expiresAt?.epochSeconds)
        assertEquals("a", (good.claims["tenant"] as JsonPrimitive).content)
        assertEquals("Introspection(subject=joe, clientId=web, scopes=[read, write])", good.toString())

        // A token for this resource server, for another one, and one that names nobody.
        assertEquals(good, attempt { api.introspect("good", audience = "https://api.example.com") }.getOrNull())
        assertEquals(Either.Right(null), attempt { api.introspect("good", audience = "https://billing.example.com") })
        assertEquals(emptySet(), attempt { api.introspect("bare", audience = "https://api.example.com") }.getOrNull()!!.scopes)
        // An audience that is said, and is nobody or no name, is not this resource server.
        for (token in ["nobody", "odd"]) assertEquals(Either.Right(null), attempt { api.introspect(token, audience = "https://api.example.com") }, token)

        // Not in use: the issuer says so, or says a time that is over or not yet there.
        for (token in ["revoked", "old", "early"]) assertEquals(Either.Right(null), attempt { api.introspect(token) }, token)
        // No answer of the standard, and a token of another issuer.
        for (token in ["text", "none", "foreign"]) assertEquals(true, attempt { api.introspect(token) }.leftOrNull() is BadResponse, token)
        assertEquals(Either.Left(OAuthError("invalid_client")), attempt { api.introspect("refused") })

        // An issuer that is away says nothing of a token, and one without the endpoint is not asked.
        val away = OAuthClient(HttpClient { Response(Status.ServiceUnavailable) }, basic, introspectionUrl = "https://id.example.com/introspect")
        assertEquals(true, attempt { away.introspect("good") }.leftOrNull() is BadResponse)
        assertFailsWith<IllegalStateException> { attempt { OAuthClient(issuer.http, basic).introspect("good") } }
        assertFailsWith<IllegalArgumentException> { OAuthClient(issuer.http, basic, introspectionUrl = "http://id.example.com/introspect") }

        // An issuer that says how a client is known at this endpoint, and not as this one is, is not sent its secret (RFC 8414, 2).
        val asked = issuer.forms.size
        val signed = attempt { OAuthClient(issuer.http, basic, metadata.copy(introspectionAuthentications = setOf("private_key_jwt"), revocationEndpoint = "https://id.example.com/revoke", revocationAuthentications = setOf("private_key_jwt"))) }.getOrNull()!!
        assertEquals(Either.Left(BadResponse("The introspection endpoint of https://id.example.com takes [private_key_jwt] of a client, and not client_secret_basic.")), attempt { signed.introspect("good") })
        assertEquals(true, attempt { signed.revoke("good") }.leftOrNull() is BadResponse)
        assertEquals(asked, issuer.forms.size)
        // A resource server that is known at the introspection endpoint alone asks there, and is given no token.
        val asker = attempt { OAuthClient(issuer.http, basic, metadata.copy(clientAuthentications = setOf("private_key_jwt"), introspectionAuthentications = setOf("client_secret_basic"))) }.getOrNull()!!
        assertEquals(setOf("read", "write"), attempt { asker.introspect("good") }.getOrNull()!!.scopes)
        assertEquals(true, attempt { asker.clientCredentials() }.leftOrNull() is BadResponse)
        val listed = attempt { OAuthClient(issuer.http, basic, metadata.copy(introspectionAuthentications = setOf("client_secret_basic"))) }.getOrNull()!!
        assertEquals(setOf("read", "write"), attempt { listed.introspect("good") }.getOrNull()!!.scopes)
    }

    @Test
    fun `a login is pushed to an issuer that takes it and the browser carries a reference`() = runTest {
        val reference = "urn:ietf:params:oauth:request_uri:6esc_11ACC5bwc014ltc14eY22c"
        val issuer = Asked { form ->
            when {
                form["scope"] == "root" -> json("""{"error":"invalid_scope"}""", Status.BadRequest)
                form["scope"] == "empty" -> json("""{"expires_in":60}""", Status.Created)
                form["scope"] == "ok" -> json("""{"request_uri":"$reference"}""")
                form["scope"] == "words" -> json("""{"request_uri":"not a uri","expires_in":60}""", Status.Created)
                form["scope"] == "escape" -> json("""{"request_uri":"urn:x%zz","expires_in":60}""", Status.Created)
                else -> json("""{"request_uri":"$reference","expires_in":60}""", Status.Created)
            }
        }
        val metadata = IssuerMetadata(
            "https://id.example.com", "https://id.example.com/authorize", "https://id.example.com/token",
            pushedAuthorizationEndpoint = "https://id.example.com/par",
        )
        val app = attempt { OAuthClient(issuer.http, basic, metadata) }.getOrNull()!!
        val login = attempt { app.authorization("https://app.example.com/callback", ["read"], ["prompt" to "login"]) }.getOrNull()!!
        // The issuer was sent the whole request, by the client that says who it is (RFC 9126, 2.1).
        assertEquals("https://id.example.com/par", issuer.urls[0])
        assertEquals("Basic YXBwOnNlY3JldA==", issuer.authorizations[0])
        assertEquals(
            mapOf(
                "response_type" to "code", "client_id" to "app", "redirect_uri" to "https://app.example.com/callback", "state" to login.state,
                "code_challenge" to challenge(login.codeVerifier), "code_challenge_method" to "S256", "scope" to "read", "prompt" to "login",
            ),
            issuer.forms[0],
        )
        // And the browser of the user carries the reference, and nothing of the request (4).
        assertEquals("https://id.example.com/authorize?client_id=app&request_uri=urn%3Aietf%3Aparams%3Aoauth%3Arequest_uri%3A6esc_11ACC5bwc014ltc14eY22c", login.url)

        // A refusal of the issuer is told where the login starts, and so is what is no answer of the standard: without a reference, or a 200.
        assertEquals(Either.Left(OAuthError("invalid_scope")), attempt { app.authorization("https://app.example.com/callback", ["root"]) })
        for (scope in ["empty", "ok", "words", "escape"]) assertEquals(true, attempt { app.authorization("https://app.example.com/callback", [scope]) }.leftOrNull() is BadResponse, scope)
        // What is pushed is a request, and no reference to another one.
        assertFailsWith<IllegalArgumentException> { attempt { app.authorization("https://app.example.com/callback", parameters = ["request_uri" to "urn:x"]) } }

        // A client that authenticates in the form, or with nothing, does so here as at the token endpoint.
        val post = OAuthClient(issuer.http, ClientAuthentication.Post("app", "secret"), authorizationUrl = "https://id.example.com/authorize", pushedAuthorizationUrl = "https://id.example.com/par")
        post.started("https://app.example.com/callback")
        assertEquals(listOf("app", "secret", null), listOf(issuer.forms.last()["client_id"], issuer.forms.last()["client_secret"], issuer.authorizations.last()))
        val public = OAuthClient(issuer.http, ClientAuthentication.Public("device"), authorizationUrl = "https://id.example.com/authorize", pushedAuthorizationUrl = "https://id.example.com/par")
        public.started("https://app.example.com/callback")
        assertEquals(listOf("device", null, null), listOf(issuer.forms.last()["client_id"], issuer.forms.last()["client_secret"], issuer.authorizations.last()))

        // A client that was told to push nothing writes the request in the URL, and asks nobody.
        val asked = issuer.forms.size
        val never = attempt { OAuthClient(issuer.http, basic, metadata, pushed = PushedRequests.Never) }.getOrNull()!!
        assertEquals(true, never.started("https://app.example.com/callback").url.startsWith("https://id.example.com/authorize?response_type=code&client_id=app&"))
        assertEquals(asked, issuer.forms.size)
        // An issuer that takes nothing else, and one that does not take it, are found when the metadata is read (5).
        val strict = metadata.copy(pushedRequestsRequired = true)
        assertEquals(true, attempt { OAuthClient(issuer.http, basic, strict, pushed = PushedRequests.Never); Unit }.leftOrNull() is BadResponse)
        assertEquals(true, attempt { OAuthClient(issuer.http, basic, strict.copy(pushedAuthorizationEndpoint = null)); Unit }.leftOrNull() is BadResponse)
        assertEquals(true, attempt { OAuthClient(issuer.http, basic, metadata.copy(pushedAuthorizationEndpoint = null), pushed = PushedRequests.Always); Unit }.leftOrNull() is BadResponse)
        assertEquals(true, attempt { OAuthClient(issuer.http, basic, metadata.copy(pushedAuthorizationEndpoint = "http://id.example.com/par")); Unit }.leftOrNull() is BadResponse)
        assertFailsWith<IllegalArgumentException> { OAuthClient(issuer.http, basic, pushedAuthorizationUrl = "https://id.example.com/par") }
    }

    @Test
    fun `a token is asked for the APIs that it is for at the login and at every grant`() = runTest {
        val issuer = Asked { json(token) }
        val app = OAuthClient(issuer.http, basic, tokenUrl = "https://id.example.com/token", authorizationUrl = "https://id.example.com/authorize")
        val apis = listOf("https://api.example.com/v1", "urn:example:files")

        // The login says them to the issuer (RFC 8707, 2.1), keeps them, and the token request says them again (2.2).
        val login = attempt { app.authorization("https://app.example.com/callback", ["read"], ["resource" to apis[0], "resource" to apis[1]]) }.getOrNull()!!
        assertEquals(apis, requestOrNull(GET, "/?" + login.url.substringAfter('?'))!!.query.all("resource"))
        assertEquals(apis, login.resources)
        attempt { app.exchange(login, Callback("c", login.state)) }.getOrNull()!!
        assertEquals(apis, issuer.resources.last())

        // A refresh asks for a token of one of them, and a client for a token of its own.
        attempt { app.refresh("r", resources = [apis[1]]) }.getOrNull()!!
        assertEquals(listOf(apis[1]), issuer.resources.last())
        attempt { app.clientCredentials(resources = apis) }.getOrNull()!!
        assertEquals(apis, issuer.resources.last())
        attempt { app.clientCredentialsTokens(resources = [apis[0]]).token() }.getOrNull()!!
        assertEquals(listOf(apis[0]), issuer.resources.last())
        attempt { app.userTokens(Tokens("a", "Bearer", 1, "r"), Clock.System.now() - 1.hours, resources = [apis[0]]).token() }.getOrNull()!!
        assertEquals(listOf("refresh_token", apis[0]), listOf(issuer.forms.last()["grant_type"], issuer.resources.last().single()))
        // Nothing is said when nothing was asked.
        attempt { app.clientCredentials() }.getOrNull()!!
        assertEquals(emptyList(), issuer.resources.last())

        // A name that is no absolute URI, or that has a fragment, is a mistake of the program, and the issuer is not asked (2).
        val asked = issuer.forms.size
        for (name in ["https://api.example.com:8443/v1?tenant=a", "https://[2001:db8::1]/v1", "urn:example:api", "https://user@api.example.com/a%20b"]) assertEquals(true, absoluteUri(name), name)
        val malformed = ["https://example.com:abc/path", "https://[broken/path", "https://example.com/a[b]", "https://api.example.com/a b", "https://api.example.com/%zz", "1https://x"]
        for (wrong in ["api", "/v1", "https://api.example.com/v1#top", "https:"] + malformed) {
            assertFailsWith<IllegalArgumentException>(wrong) { attempt { app.clientCredentials(resources = [wrong]) } }
            assertFailsWith<IllegalArgumentException>(wrong) { attempt { app.refresh("r", resources = [wrong]) } }
            assertFailsWith<IllegalArgumentException>(wrong) { attempt { app.authorization("https://app.example.com/callback", parameters = ["resource" to wrong]) } }
        }
        assertEquals(asked, issuer.forms.size)

        // An issuer that does not know the API says so (2).
        val strict = Asked { json("""{"error":"invalid_target"}""", Status.BadRequest) }
        val refused = OAuthClient(strict.http, basic, tokenUrl = "https://id.example.com/token")
        assertEquals(Either.Left(OAuthError("invalid_target")), attempt { refused.clientCredentials(resources = apis) })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a device waits for its user and asks less often when it is told to`() = runTest {
        val answers = ArrayDeque(listOf(
            // Google's `verification_url`, and a number in a string.
            json("""{"device_code":"d-1","user_code":"WDJB-MJHT","verification_url":"https://id.example.com/device","expires_in":"1800","interval":5}"""),
            json("""{"error":"authorization_pending"}""", Status.BadRequest),
            json("""{"error":"slow_down"}""", Status.BadRequest),
            json(token),
        ))
        val issuer = Asked { answers.removeFirst() }
        val client = OAuthClient(issuer.http, ClientAuthentication.Public("tv"), tokenUrl = "https://id.example.com/token", deviceAuthorizationUrl = "https://id.example.com/device_authorization")
        val device = attempt { client.deviceAuthorization(["profile"]) }.getOrNull()!!
        assertEquals(DeviceAuthorization("d-1", "WDJB-MJHT", "https://id.example.com/device", null, 1800, 5), device)
        assertEquals(mapOf("scope" to "profile", "client_id" to "tv"), issuer.forms[0])
        assertEquals(false, "d-1" in device.toString())

        val started = currentTime
        assertEquals(Either.Right(Tokens("a", "Bearer")), attempt { client.deviceTokens(device) })
        // Five seconds, five again, and ten after `slow_down`.
        assertEquals(20_000, currentTime - started)
        assertEquals(mapOf("grant_type" to "urn:ietf:params:oauth:grant-type:device_code", "device_code" to "d-1", "client_id" to "tv"), issuer.forms[1])
        assertEquals(4, issuer.forms.size)
    }

    @Test
    fun `a device stops waiting when the user refuses or the codes are over`() = runTest {
        val client = { answer: String ->
            Asked { json(answer, Status.BadRequest) }.let { it to OAuthClient(it.http, ClientAuthentication.Public("tv"), tokenUrl = "https://id.example.com/token", deviceAuthorizationUrl = "https://id.example.com/d") }
        }
        val device = DeviceAuthorization("d-1", "WDJB-MJHT", "https://id.example.com/device", null, expiresIn = 12, interval = 5)
        val [_, refused] = client("""{"error":"access_denied"}""")
        assertEquals(Either.Left(OAuthError("access_denied")), attempt { refused.deviceTokens(device) })
        val [issuer, waiting] = client("""{"error":"authorization_pending"}""")
        assertEquals(Either.Left(OAuthError("expired_token", "The user did not log in within 12 seconds.")), attempt { waiting.deviceTokens(device) })
        assertEquals(2, issuer.forms.size)
        // A login on a device is started where the issuer has it, or not at all.
        assertFailsWith<IllegalStateException> { attempt { OAuthClient(issuer.http, basic).deviceAuthorization() } }
    }
}
