package http.oidc.tests

import arrow.core.raise.Raise
import arrow.core.raise.either
import arrow.fx.coroutines.resourceScope
import http.Authentication
import http.Bound
import http.Content
import http.Endpoint
import http.Headers
import http.HttpClient
import http.Method.GET
import http.Method.POST
import http.Request
import http.Response
import http.Security
import http.Status
import http.case
import http.clientCredentials
import http.decodeToString
import http.invoke
import http.java.javaClient
import http.oauth.Callback
import http.oauth.ClientAuthentication
import http.oauth.OAuthClient
import http.oauth.OAuthProblem
import http.oauth.PushedRequests
import http.oauth.clientCredentialsTokens
import http.oauth.dpop
import http.oauth.with
import http.oidc.OpenIdClient
import http.oidc.OpenIdTokens
import http.oidc.StandardClaims
import http.ok
import http.requestOrNull
import http.routes
import http.secured
import http.server
import http.text
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.SigningKey
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.testcontainers.DockerClientFactory
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.Transferable
import org.testcontainers.utility.DockerImageName

/**
 * The client of `http-oauth` and `http-oidc`, and an API of bound tokens, against Keycloak: an issuer that we did not write
 * reads what we send, and we read what it answers. It runs in Docker, and fails without it: a check that is skipped is not seen to be.
 */
class KeycloakTest {
    @Test
    fun `a client asks for a token of its own and the issuer says whether it is in use`() = live { http, issuer ->
        val app = OAuthClient(http, issuer, client)
        val tokens = ok { app.clientCredentials() }
        assertEquals("Bearer", tokens.tokenType)
        // What the issuer says of its token (RFC 7662), until the token is revoked (RFC 7009).
        val about = assertNotNull(ok { app.introspect(tokens.accessToken) })
        assertEquals("app", about.clientId)
        assertEquals(issuer, about.issuer)
        ok { app.revoke(tokens.accessToken) }
        assertNull(ok { app.introspect(tokens.accessToken) })
        assertNull(ok { app.introspect("no token of this issuer") })
    }

    @Test
    fun `a user logs in with a pushed request and the claims of the ID token are read`() = live { http, issuer ->
        // Keycloak says where a login is pushed to, so this one is (RFC 9126): the URL of the browser has a reference and no more.
        val openId = OpenIdClient<StandardClaims>(http, issuer, client, pushed = PushedRequests.Always)
        val signedIn = login(http, openId) { url -> assertTrue("request_uri=" in url && "redirect_uri" !in url, url) }
        assertEquals("alice", signedIn.claims.preferredUsername)
        assertEquals("alice@example.com", signedIn.claims.email)
        // The UserInfo endpoint is about the same user (OpenID Connect Core, 5.3.2).
        assertEquals(signedIn.subject, ok { openId.userInfo(signedIn) }.subject)
        // A refresh gives new tokens, and an ID token that Keycloak adds is about the same user (12.2).
        val renewed = ok { openId.oauth.refresh(assertNotNull(signedIn.tokens.refreshToken)) }
        assertNotEquals(signedIn.tokens.accessToken, renewed.accessToken)
        assertEquals(signedIn.subject, ok { openId.signedIn(renewed, subject = signedIn.subject) }?.subject)
    }

    @Test
    fun `a login without a pushed request ends the same way`() = live { http, issuer ->
        val openId = OpenIdClient<StandardClaims>(http, issuer, client, pushed = PushedRequests.Never)
        val signedIn = login(http, openId) { url -> assertTrue("redirect_uri=" in url, url) }
        assertEquals("alice", signedIn.claims.preferredUsername)
    }

    @Test
    fun `a token is bound to the key of the client and an API takes it with a proof`() = live { http, issuer ->
        val key = SigningKey.generate(Algorithm.ES256)
        val app = OAuthClient(http, issuer, client, dpop = key)
        // The issuer binds the token to the key of the proof (RFC 9449, 5), and says so of it (6.1).
        val tokens = ok { app.clientCredentials() }
        assertEquals("DPoP", tokens.tokenType)
        val about = assertNotNull(ok { app.introspect(tokens.accessToken) })
        assertEquals(key.thumbprint(), ((about.claims["cnf"] as JsonObject)["jkt"] as JsonPrimitive).content)

        // An API of ours that asks the issuer about each token, and holds the request to the key that the issuer says.
        val reader = OAuthClient(http, issuer, client)
        val oauth = Security.oauth2(clientCredentials("$issuer/protocol/openid-connect/token")).protectedResource("https://api.example.com")
        val dpop = oauth.dpop()
        val me = Endpoint(GET, "me", ok(text()), case(Status.Unauthorized)).secured(dpop)
        val authentication = Authentication(dpop, scopes = { _: String -> emptySet() }) { token: String ->
            val said = either<OAuthProblem, _> { reader.introspect(token) }.getOrNull() ?: raise(Status.Unauthorized)
            Bound(said.clientId.orEmpty(), ((said.claims["cnf"] as? JsonObject)?.get("jkt") as? JsonPrimitive)?.content)
        }
        val api = HttpClient(routes(me.server(authentication) { who -> who }))
        assertEquals("app", either<Status.Unauthorized, String> { context(api.with(dpop, app.clientCredentialsTokens())) { me() } }.getOrNull())
        // The same token without a proof, or as a bearer token, opens nothing (7.1, 7.2).
        assertEquals(Status.Unauthorized, api(Request(GET, ["me"], headers = ["Authorization" to "DPoP ${tokens.accessToken}"])).status)
        assertEquals(Status.Unauthorized, api(Request(GET, ["me"], headers = ["Authorization" to "Bearer ${tokens.accessToken}"])).status)
    }

    @Test
    fun `a user logs in with a key and the UserInfo endpoint takes the bound token`() = live { http, issuer ->
        val openId = OpenIdClient<StandardClaims>(http, issuer, client, dpop = SigningKey.generate(Algorithm.ES256))
        val signedIn = login(http, openId) { }
        assertEquals("DPoP", signedIn.tokens.tokenType)
        assertEquals("alice", ok { openId.userInfo(signedIn) }.preferredUsername)
    }

    private val client = ClientAuthentication.Basic("app", "app-secret")

    /** What [block] gave, and a failed test with the problem that it raised. */
    private suspend fun <A> ok(block: suspend context(Raise<OAuthProblem>) () -> A): A = either { block() }.fold({ fail("$it") }, { it })

    /**
     * A login as a browser makes it: the page of Keycloak is asked for, its form is sent with the name and the password of the
     * user, and Keycloak sends the browser back with a code, which the client changes for tokens.
     */
    private suspend fun login(http: HttpClient, openId: OpenIdClient<StandardClaims>, sent: (url: String) -> Unit): OpenIdTokens<StandardClaims> {
        val authorization = ok { openId.authorization(REDIRECT, setOf("profile", "email")) }
        sent(authorization.url)
        // Keycloak sends a pushed login on to its page, and a browser follows with the cookies that it was given.
        var page = http(assertNotNull(requestOrNull(GET, authorization.url)))
        var cookies = page.headers.all("Set-Cookie").map { it.substringBefore(';') }
        while (page.status == Status.Found) {
            val next = assertNotNull(page.headers["Location"])
            assertTrue(next.startsWith(openId.issuer), "Keycloak sends the browser to $next before anyone logged in")
            page = http(assertNotNull(requestOrNull(GET, next, ["Cookie" to cookies.joinToString("; ")])))
            cookies = cookies + page.headers.all("Set-Cookie").map { it.substringBefore(';') }
        }
        assertEquals(Status.Ok, page.status, "the login page")
        val action = assertNotNull(Regex("""<form[^>]*action="([^"]+)"""").find((page.body as Content).decodeToString()), "the form of the login page").groupValues[1].replace("&amp;", "&")
        val headers: Headers = ["Content-Type" to "application/x-www-form-urlencoded", "Cookie" to cookies.joinToString("; ")]
        val back = http(assertNotNull(requestOrNull(POST, action, headers, Content("username=alice&password=alice-password"))))
        assertEquals(Status.Found, back.status, "the answer to the form")
        val query = assertNotNull(requestOrNull(GET, assertNotNull(back.headers["Location"]))).query
        return ok { openId.exchange(authorization, Callback(code = query["code"], state = query["state"], error = query["error"], issuer = query["iss"])) }
    }

    private fun live(test: suspend (http: HttpClient, issuer: String) -> Unit) = runBlocking(Dispatchers.Default) {
        resourceScope { test(javaClient(), keycloak) }
    }

    internal companion object {
        private const val REDIRECT = "https://app.example.com/callback"

        // Keycloak answers introspection requests from app for tokens with this audience.
        private const val AUDIENCE = """
          "protocolMappers": [{
            "name": "audience", "protocol": "openid-connect", "protocolMapper": "oidc-audience-mapper",
            "config": {"included.client.audience": "app", "access.token.claim": "true", "introspection.token.claim": "true"}
          }]
        """

        private fun viewer(origin: String) = """
          {
            "clientId": "docs", "publicClient": true, "enabled": true, "standardFlowEnabled": true,
            "redirectUris": ["$origin/team/api/scalar", "$origin/team/api/swagger/oauth2-redirect.html"],
            "webOrigins": ["$origin"],
            "attributes": {"pkce.code.challenge.method": "S256"},
            $AUDIENCE
          },
        """

        /**
         * One user, a confidential client for the API and an optional public client for the viewers.
         */
        private fun realm(browserOrigin: String?) = """
        {
          "realm": "test", "enabled": true,
          "clients": [${browserOrigin?.let(::viewer).orEmpty()}{
            "clientId": "app", "secret": "app-secret", "enabled": true, "publicClient": false,
            "standardFlowEnabled": true, "serviceAccountsEnabled": true, "directAccessGrantsEnabled": false,
            "redirectUris": ["https://app.example.com/callback"],
            $AUDIENCE
          }],
          "users": [{
            "username": "alice", "enabled": true, "email": "alice@example.com", "emailVerified": true,
            "firstName": "Alice", "lastName": "Liddell",
            "credentials": [{"type": "password", "value": "alice-password", "temporary": false}]
          }]
        }
        """

        /** The issuer: started for the first test that asks, and stopped with the JVM. */
        val keycloak: String by lazy { startKeycloak() }

        fun startKeycloak(browserOrigin: String? = null): String {
            check(DockerClientFactory.instance().isDockerAvailable) { "Keycloak runs in Docker, and Docker is not running: start it." }
            val container = Keycloak()
                .withExposedPorts(8080)
                .withCopyToContainer(Transferable.of(realm(browserOrigin)), "/opt/keycloak/data/import/realm.json")
                .withCommand("start-dev", "--import-realm")
                .waitingFor(Wait.forHttp("/realms/test/.well-known/openid-configuration").forPort(8080).withStartupTimeout(Duration.ofMinutes(5)))
            container.start()
            return "http://localhost:${container.getMappedPort(8080)}/realms/test"
        }
    }
}

private class Keycloak : GenericContainer<Keycloak>(DockerImageName.parse("quay.io/keycloak/keycloak:26.8.4"))
