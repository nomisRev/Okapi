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
        val http = HttpClient { request: Request ->
            // A form is a query in a body.
            val form = requestOrNull(GET, "/?" + request.body.decodeToString())!!.query.let { query -> (0 until query.size).associate { query.name(it) to query.value(it) } }
            forms += form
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
