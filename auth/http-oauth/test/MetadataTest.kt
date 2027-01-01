package http.oauth

import arrow.core.Either
import http.Content
import http.HttpClient
import http.decodeToString
import http.Method
import http.routes
import http.Origin
import http.Request
import http.Response
import http.Status
import http.requestOrNull
import http.clientCredentials
import http.Security
import http.target
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MetadataTest {
    private val basic = ClientAuthentication.Basic("app", "secret")

    private fun json(text: String) = Response(Status.Ok, ["Content-Type" to "application/json"], Content(text))

    /** A web where each URL answers what [pages] says, and nothing else is there. */
    private class Web(val pages: Map<String, Response>) {
        val asked = mutableListOf<String>()
        val http = HttpClient { request: Request ->
            val url = "${request.origin}${request.target()}"
            asked += url
            pages[url] ?: Response(Status.NotFound)
        }
    }

    @Test
    fun `a client is made of what the issuer says of itself`() = runTest {
        val web = Web(mapOf(
            "https://id.example.com/.well-known/openid-configuration" to json(
                """{"issuer":"https://id.example.com","authorization_endpoint":"https://id.example.com/authorize","token_endpoint":"https://tokens.example.com/v2/token?tenant=a",
                   "jwks_uri":"https://id.example.com/keys","code_challenge_methods_supported":["plain","S256"],"authorization_response_iss_parameter_supported":true,"something_new":[1]}""",
            ),
            "https://tokens.example.com/v2/token?tenant=a" to json("""{"access_token":"a","token_type":"Bearer"}"""),
        ))
        val app = attempt { OAuthClient.discover(web.http, "https://id.example.com", basic) }.getOrNull()!!
        assertEquals("https://id.example.com", app.issuer)
        assertEquals(true, app.started("https://app.example.com/callback").url.startsWith("https://id.example.com/authorize?response_type=code&client_id=app&"))
        // The token endpoint is on another host than the issuer, and has a query of its own: both are kept.
        assertEquals(Either.Right(Tokens("a", "Bearer")), attempt { app.clientCredentials() })
        assertEquals(listOf("https://id.example.com/.well-known/openid-configuration", "https://tokens.example.com/v2/token?tenant=a"), web.asked)
        // And the issuer said that it names itself in a redirect, so one without a name is not its own.
        val login = app.started("https://app.example.com/callback")
        assertEquals(Either.Left(BadCallback("The issuer is null, and https://id.example.com is expected.")), attempt { app.exchange(login, Callback("c", login.state)) })
    }

    @Test
    fun `the metadata is read by the first call that needs it and once`() = runTest {
        val pages = mutableMapOf("https://id.example.com/token" to json("""{"access_token":"a","token_type":"Bearer"}"""))
        val web = Web(pages)
        // Nothing is asked when the client is made, so an application starts while its issuer is away.
        val app = OAuthClient(web.http, "https://id.example.com", basic)
        assertEquals(emptyList(), web.asked)
        // A read that fails is raised to the call, and not remembered.
        assertEquals(true, attempt { app.clientCredentials() }.leftOrNull() is BadResponse)
        assertEquals(true, attempt { app.discover() }.isLeft())
        pages["https://id.example.com/.well-known/openid-configuration"] =
            json("""{"issuer":"https://id.example.com","authorization_endpoint":"https://id.example.com/authorize","token_endpoint":"https://id.example.com/token"}""")
        web.asked.clear()
        assertEquals(Either.Right(Tokens("a", "Bearer")), attempt { app.clientCredentials() })
        assertEquals(true, app.started("https://app.example.com/callback").url.startsWith("https://id.example.com/authorize?"))
        assertEquals(true, attempt { app.discover() }.isRight())
        assertEquals(1, web.asked.count { it.endsWith("/.well-known/openid-configuration") })
        // An issuer that is no URL of https is refused when the client is made.
        assertFailsWith<IllegalArgumentException> { OAuthClient(web.http, "http://id.example.com", basic) }
    }

    @Test
    fun `an issuer without an OpenID configuration is asked where OAuth has it`() = runTest {
        val web = Web(mapOf(
            "https://example.com/.well-known/oauth-authorization-server/tenant/1" to json("""{"issuer":"https://example.com/tenant/1","token_endpoint":"https://example.com/tenant/1/token"}"""),
        ))
        val metadata = attempt { issuerMetadata(web.http, "https://example.com/tenant/1") }
        assertEquals(Either.Right(IssuerMetadata("https://example.com/tenant/1", tokenEndpoint = "https://example.com/tenant/1/token")), metadata)
        assertEquals(listOf("https://example.com/tenant/1/.well-known/openid-configuration", "https://example.com/.well-known/oauth-authorization-server/tenant/1"), web.asked)
    }

    @Test
    fun `metadata that is elsewhere is not followed`() = runTest {
        val web = Web(mapOf("https://id.example.com/.well-known/openid-configuration" to Response(Status(302), ["Location" to "https://other.example.com/.well-known/openid-configuration"])))
        assertEquals(
            Either.Left(BadResponse("https://id.example.com/.well-known/openid-configuration answered a redirect (302), and the metadata of an issuer is read at no other place (RFC 8414, 3.1).")),
            attempt { issuerMetadata(web.http, "https://id.example.com") },
        )
        assertEquals(1, web.asked.size)
    }

    @Test
    fun `metadata that is not of the issuer that was asked is refused`() = runTest {
        val place = "https://id.example.com/.well-known/openid-configuration"
        val answers = listOf(
            // It could name the endpoints of anybody (RFC 8414, 3.3).
            json("""{"issuer":"https://evil.example.com","token_endpoint":"https://evil.example.com/token"}""") to "$place: the issuer is https://evil.example.com, and https://id.example.com was asked",
            json("""{"issuer":"https://id.example.com/","token_endpoint":"https://id.example.com/token"}""") to "$place: the issuer is https://id.example.com/, and https://id.example.com was asked",
            Response(Status.InternalServerError) to "$place: The response has the undeclared status 500",
            Response(Status.Ok, ["Content-Type" to "text/html"], Content("<html>")) to "$place: body: is text/html",
            json("""{"token_endpoint":"https://id.example.com/token"}""") to "$place: body: ",
        )
        for ([answer, said] in answers) {
            val problem = attempt { issuerMetadata(Web(mapOf(place to answer)).http, "https://id.example.com") }.leftOrNull()
            assertEquals(true, problem is BadResponse && problem.reason.startsWith(said), "$said: $problem")
        }
        // Nothing at either place.
        val nowhere = attempt { issuerMetadata(Web(emptyMap()).http, "https://id.example.com") }.leftOrNull()
        assertEquals(BadResponse("https://id.example.com/.well-known/oauth-authorization-server: The response has the undeclared status 404 (Not Found)"), nowhere)
    }

    @Test
    fun `a client that the issuer cannot take fails when it is made`() = runTest {
        val http = HttpClient { Response(Status.NotFound) }
        val cases = listOf(
            IssuerMetadata("https://id.example.com") to "The metadata of https://id.example.com has no token_endpoint.",
            IssuerMetadata("https://id.example.com", tokenEndpoint = "https://id.example.com/t", clientAuthentications = setOf("private_key_jwt")) to "https://id.example.com takes [private_key_jwt] of a client, and not client_secret_basic.",
            IssuerMetadata("https://id.example.com", tokenEndpoint = "https://id.example.com/t", codeChallenges = setOf("plain")) to "https://id.example.com takes the code challenges [plain], and not S256.",
        )
        for ([metadata, said] in cases) assertEquals(Either.Left(BadResponse(said)), attempt { OAuthClient(http, basic, metadata) }.map { })
        // An issuer that does not say takes Basic (RFC 8414, 2).
        assertEquals(true, attempt { OAuthClient(http, basic, IssuerMetadata("https://id.example.com", tokenEndpoint = "https://id.example.com/t")) }.isRight())
        // A client without a secret is taken where the list does not say `none`: Google and Microsoft list none and take one.
        val google = IssuerMetadata("https://id.example.com", tokenEndpoint = "https://id.example.com/t", clientAuthentications = setOf("client_secret_post", "client_secret_basic"))
        assertEquals(true, attempt { OAuthClient(http, ClientAuthentication.Public("device"), google) }.isRight())
    }

    @Test
    fun `metadata that sends a secret in the clear or nowhere is refused`() = runTest {
        val http = HttpClient { Response(Status.NotFound) }
        val cases = listOf(
            IssuerMetadata("https://id.example.com", tokenEndpoint = "/token") to "The token_endpoint of https://id.example.com is no whole URL: `/token`.",
            IssuerMetadata("https://id.example.com", tokenEndpoint = "http://evil.example.net/token") to "The token_endpoint of https://id.example.com is a URL of https, and of http only on this machine or a host of plainHttp, and this is `http://evil.example.net/token`.",
            IssuerMetadata("https://id.example.com", tokenEndpoint = "ftp://id.example.com/token") to "The token_endpoint of https://id.example.com is a URL of https, and of http only on this machine or a host of plainHttp, and this is `ftp://id.example.com/token`.",
            IssuerMetadata("https://id.example.com", tokenEndpoint = "https://id.example.com/t", authorizationEndpoint = "javascript:alert(1)") to "The authorization_endpoint of https://id.example.com is a URL of https, and of http only on this machine or a host of plainHttp, and this is `javascript:alert(1)`.",
            IssuerMetadata("https://id.example.com", tokenEndpoint = "https://id.example.com/t", authorizationEndpoint = "https://id.example.com/a#x") to "The authorization_endpoint of https://id.example.com has no fragment, and this is `https://id.example.com/a#x`.",
        )
        for ([metadata, said] in cases) assertEquals(Either.Left(BadResponse(said)), attempt { OAuthClient(http, basic, metadata) }.map { })
        // And an issuer is asked over TLS, at a URL without a query (RFC 8414, 2).
        for (issuer in listOf("http://id.example.com", "id.example.com", "https://id.example.com?x=1", "https://id.example.com#x")) {
            val thrown = try {
                attempt { issuerMetadata(http, issuer) }
                null
            } catch (e: IllegalArgumentException) {
                e
            }
            assertEquals(true, thrown != null, issuer)
        }
    }

    @Test
    fun `a whole URL is sent to its own origin and a path to the one of the client`() = runTest {
        val seen = mutableListOf<Request>()
        val http = HttpClient { request: Request -> seen += request; json("""{"access_token":"a","token_type":"Bearer"}""") }
        attempt { OAuthClient(http, basic, "https://id.example.com:8443/oauth/token").clientCredentials() }
        attempt { OAuthClient(http, basic, "/oauth/token").clientCredentials() }
        assertEquals(listOf(Origin("https://id.example.com:8443"), null), seen.map { it.origin })
        assertEquals(listOf(listOf("oauth", "token"), listOf("oauth", "token")), seen.map { it.path })
    }

    @Test
    fun `an API says which issuer gives its tokens and a client reads it there`() = runTest {
        val billing = ProtectedResource("https://example.com/billing", ["https://id.example.com"], scopes = ["read", "write"], bearerMethods = ["header"], name = "Billing")
        val api = routes(protectedResource(billing))
        val served = api(Request(Method.GET, listOf(".well-known", "oauth-protected-resource", "billing")))
        assertEquals(Status.Ok, served.status)
        val document = served.body.decodeToString()
        assertEquals(
            """{"resource":"https://example.com/billing","authorization_servers":["https://id.example.com"],"scopes_supported":["read","write"],"bearer_methods_supported":["header"],"resource_name":"Billing"}""",
            document,
        )
        assertEquals(Status.NotFound, api(Request(Method.GET, listOf(".well-known", "oauth-protected-resource"))).status)
        // An API that is named by its host alone has the document at the root of the well-known place.
        val root = routes(protectedResource(ProtectedResource("https://api.example.com")))
        assertEquals("""{"resource":"https://api.example.com"}""", root(Request(Method.GET, listOf(".well-known", "oauth-protected-resource"))).body.decodeToString())

        // A name with an escape in its path is served where a request for it arrives: with the escape undone.
        val spaced = routes(protectedResource(ProtectedResource("https://example.com/my%20api/v1")))
        assertEquals(Status.Ok, spaced(requestOrNull(Method.GET, "/.well-known/oauth-protected-resource/my%20api/v1")!!).status)
        // A name whose path the router cannot tell from another has no route, and says so where it is made.
        for (name in ["https://example.com/team//billing", "https://example.com/team%2Fbilling", "https://example.com/billing/"]) assertFailsWith<IllegalArgumentException>(name) { protectedResource(ProtectedResource(name)) }
        // A name is a URL of https (RFC 9728, 1.2), or of this machine.
        val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
        assertFailsWith<IllegalArgumentException> { oauth.protectedResource("http://api.example.com") }
        assertEquals("http://localhost:8080/v1", oauth.protectedResource("http://localhost:8080/v1").resource)
        // And of a host that was said to be reached without TLS, as an issuer is.
        assertEquals("http://api:8080", oauth.protectedResource("http://api:8080", plainHttp = ["api"]).resource)
        assertFailsWith<IllegalArgumentException> { oauth.protectedResource("http://billing:8080", plainHttp = ["api"]) }

        // The client of that API, which knows its name, or was told where to look by a 401.
        val web = Web(mapOf(
            "https://example.com/.well-known/oauth-protected-resource/billing" to json(document),
            "https://example.com/elsewhere" to json("""{"resource":"https://example.com/billing","authorization_servers":["https://id.example.com"],"new":1}"""),
            "https://example.com/.well-known/oauth-protected-resource/other" to json("""{"resource":"https://example.com/billing"}"""),
            "https://example.com/.well-known/oauth-protected-resource/moved" to Response(Status.Found, ["Location" to "https://evil.example.com/"]),
            "https://example.com/.well-known/oauth-protected-resource/text" to json("[]"),
        ))
        assertEquals(Either.Right(billing), attempt { protectedResource(web.http, "https://example.com/billing") })
        assertEquals(
            Either.Right(ProtectedResource("https://example.com/billing", ["https://id.example.com"])),
            attempt { protectedResource(web.http, "https://example.com/billing", at = "https://example.com/elsewhere") },
        )
        // A document of another resource, no document, a redirect, and what is no document (RFC 9728, 3.3).
        assertEquals(
            Either.Left(BadResponse("https://example.com/.well-known/oauth-protected-resource/other: the resource is https://example.com/billing, and https://example.com/other was asked")),
            attempt { protectedResource(web.http, "https://example.com/other") },
        )
        for (name in ["nothing", "moved", "text"]) assertEquals(true, attempt { protectedResource(web.http, "https://example.com/$name") }.leftOrNull() is BadResponse, name)
        // Read over TLS, as the metadata of an issuer is.
        assertFailsWith<IllegalArgumentException> { attempt { protectedResource(web.http, "http://example.com/billing") } }
        assertEquals(true, attempt { protectedResource(web.http, "https://example.com/billing", at = "http://example.com/x") }.leftOrNull() is BadResponse)
    }
}
