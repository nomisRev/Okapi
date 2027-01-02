package http.oidc.tests

import arrow.core.raise.either
import arrow.fx.coroutines.resourceScope
import http.*
import http.Method.GET
import http.java.javaClient
import http.netty.nettyServer
import http.oauth.ClientAuthentication
import http.oauth.Introspection
import http.oauth.OAuthClient
import http.oauth.OAuthProblem
import http.openapi.ApiInfo
import http.openapi.Viewer
import http.openapi.documentation
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class ViewerGrantTest {
    @Test
    fun `the viewers describe a protected resource behind a public prefix`() = runBlocking(Dispatchers.IO) {
        resourceScope {
            // Bind first so Keycloak can register exact redirect URIs, including the ephemeral port.
            val ready = CompletableDeferred<HttpHandler>()
            val prefix = ["team", "api"]
            val server = nettyServer({ request ->
                if (request.path.take(prefix.size) == prefix) ready.await()(request.copy(path = request.path.drop(prefix.size)))
                else Response(Status.NotFound)
            }, host = "127.0.0.1")
            val origin = "http://127.0.0.1:${server.port}"
            val browser = System.getenv("OPENAPI_VIEWER_TEST")
            val issuer = if (browser == null) KeycloakTest.keycloak else KeycloakTest.startKeycloak(origin)
            val http = javaClient()
            val reader = OAuthClient(http, issuer, ClientAuthentication.Basic("app", "app-secret"))
            val base = "$issuer/protocol/openid-connect"
            val oauth = Security.oauth2(authorizationCode("$base/auth", "$base/token"))
            val me = Endpoint(GET, "me", ok(text()), case(Status.Unauthorized)).secured(oauth, "profile")
            val auth = Authentication(oauth, granted = Introspection::scopes) { token ->
                val about = either<OAuthProblem, _> { reader.introspect(token) }.getOrNull() ?: raise(Status.Unauthorized)
                if (about.issuer != issuer || about.clientId != "docs" || "app" !in about.audiences) raise(Status.Unauthorized)
                about
            }
            val api = [me.server(auth) { principal -> principal.username ?: raise(Status.Unauthorized) }]
            val info = ApiInfo("Account", "1")
            fun docs(path: String, viewer: Viewer) = documentation(path, info, api, viewer, serverPrefix = "/team/api")
            ready.complete(routes(api + docs("scalar", Viewer.Scalar) + docs("swagger", Viewer.SwaggerUI)))
            val public = "$origin/team/api"
            assertEquals(Status.Unauthorized, http(checkNotNull(requestOrNull(GET, "$public/me"))).status)
            for (page in ["scalar", "swagger"]) {
                val response = http(checkNotNull(requestOrNull(GET, "$public/$page/openapi.json")))
                assertEquals(Status.Ok, response.status)
                assertContains(response.body.decodeToString(), "$base/auth")
            }
            // The conformance job installs pinned browser assets. Ordinary Kotlin runs need no Node or Chrome.
            if (browser != null) {
                val process = ProcessBuilder("node", browser, public, issuer).inheritIO().start()
                try {
                    assertTrue(process.waitFor(120, TimeUnit.SECONDS), "OAuth browser timeout")
                    assertEquals(0, process.exitValue(), "OAuth browser checks failed")
                } finally {
                    process.destroyForcibly()
                }
            }
        }
    }

}
