package http.netty

import arrow.core.raise.either
import arrow.fx.coroutines.resourceScope
import http.Authentication
import http.Bound
import http.HttpClient
import http.HttpHandler
import http.Method
import http.Method.CONNECT
import http.Method.GET
import http.Path
import http.Request
import http.Response
import http.Security
import http.Status
import http.WebSocketEndpoint
import http.SocketResult.Value
import http.WebSocketMessage.Text
import http.WebSocketRefused
import http.client
import http.clientCredentials
import http.connection
import http.div
import http.engine.TestCertificates
import http.oauth.ClientAuthentication
import http.oauth.OAuthClient
import http.oauth.Tokens
import http.oauth.dpop
import http.oauth.userTokens
import http.oauth.with
import http.routes
import http.server
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.JwtProblem
import io.github.nomisrev.jwt.SelfSigned
import io.github.nomisrev.jwt.SigningKey
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

class NettyWebSocketDPoPTest {
    @Test
    fun `an HTTP 2 capable client proves GET when the TLS server speaks HTTP 1 only`() = exchange(GET)

    @Test
    fun `a TLS socket negotiated over HTTP 2 proves CONNECT`() = exchange(CONNECT)

    @Test
    fun `a prior knowledge HTTP 2 socket proves CONNECT`() = exchange(CONNECT, h2c = true)

    private fun exchange(method: Method, h2c: Boolean = false) = runBlocking(Dispatchers.Default) {
        withTimeout(15000) {
            resourceScope {
                // The proof must name the actual port. Bind first and then name the protected resource.
                val app = CompletableDeferred<HttpHandler>()
                val seen = ConcurrentLinkedQueue<Request>()
                val handler: HttpHandler = { request ->
                    seen.add(request)
                    app.await()(request)
                }
                val server = nettyServer(
                    handler, host = "127.0.0.1", tls = if (h2c) null else TestCertificates.localhost,
                    http2 = if (method == GET) null else ({}), h2c = h2c,
                )
                val scheme = if (h2c) "http" else "https"
                val origin = "$scheme://127.0.0.1:${server.port}"
                val issuer = "https://id.example.com/token"
                val security = Security.oauth2(clientCredentials(issuer)).protectedResource(origin).dpop()
                val room = WebSocketEndpoint("rooms" / Path.string("name")).secured(security, "read")
                val key = SigningKey.generate(Algorithm.ES256)
                val thumbprint = key.thumbprint()
                val auth = Authentication(security, scopes = { _: String -> ["read"] }) { token ->
                    if (token != "bound") raise(Status.Unauthorized)
                    Bound("Ada", thumbprint)
                }
                val rooms = routes(room.server(auth) { name, id ->
                    send(Text("$name in $id"))
                })
                // RFC 9449, 9. Challenge the initial proof and rotate the nonce on success.
                val challenge = "DPoP error=\"use_dpop_nonce\""
                val nonces = ConcurrentLinkedQueue<String>()
                val ports = ConcurrentLinkedQueue<String>()
                app.complete { request ->
                    val response = rooms(request)
                    if (response.webSocket == null) response else {
                        val jwt = request.headers.all("DPoP").single()
                        val proof = either<JwtProblem, SelfSigned<JsonObject>> { Jwt.selfSigned(jwt, "dpop+jwt") }.getOrNull()!!
                        val nonce = proof.claims["nonce"]?.jsonPrimitive?.content
                        nonces.add(nonce.orEmpty())
                        ports.add(connection()!!.port.toString())
                        val ask = when {
                            nonce == null -> "initial"
                            request.path.last() != "refuse" -> null
                            nonce == "again" -> "final"
                            else -> "again"
                        }
                        if (ask != null) Response(Status.Unauthorized, [
                            "WWW-Authenticate" to "Bearer", "WWW-Authenticate" to challenge, "DPoP-Nonce" to ask,
                        ]) else response.copy(headers = response.headers + ("DPoP-Nonce" to "next"))
                    }
                }

                val client = nettyClient(origin, trust = [TestCertificates.authority], h2c = h2c)
                fun signedBy(signer: SigningKey): HttpClient {
                    val oauth = OAuthClient(HttpClient { fail("unexpected token exchange") },
                        ClientAuthentication.Basic("app", "secret"), tokenUrl = issuer, dpop = signer)
                    return client.with(security, oauth.userTokens(Tokens("bound", "DPoP"), Clock.System.now()))
                }

                // RFC 9449, 7.1. The very same token with another key must fail before opening.
                val id = "a/b 東京"
                assertFailsWith<WebSocketRefused> {
                    room.client(signedBy(SigningKey.generate(Algorithm.ES256)), id) { fail("accepted the wrong key") }
                }
                val authorized = signedBy(key)
                var sessions = 0
                repeat(2) {
                    assertEquals(Value(Text("Ada in $id")), room.client(authorized, id) { sessions++; receive() })
                }
                assertEquals(2, sessions)
                val refused = assertFailsWith<WebSocketRefused> {
                    room.client(authorized, "refuse") { fail("opened after a second challenge") }
                }
                assertEquals(Status.Unauthorized, refused.status)
                assertEquals(["Bearer", challenge], refused.headers.all("WWW-Authenticate"))
                assertEquals("final", refused.headers["DPoP-Nonce"])
                assertEquals(["", "initial", "next", "next", "again"], nonces.toList())
                // Each new CONNECT is a stream on the same connection. A refused GET needs a new connection.
                assertEquals(method == CONNECT, ports.first() == ports.elementAt(1))
                assertEquals(List(6) { method }, seen.map { it.method })
                for (request in seen) assertEquals(["DPoP bound"], request.headers.all("Authorization"))
                assertEquals(6, seen.map { it.headers.all("DPoP").single() }.distinct().size)
            }
        }
    }
}
