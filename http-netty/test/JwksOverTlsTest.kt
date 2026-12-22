package http.netty

import arrow.core.raise.either
import arrow.fx.coroutines.resourceScope
import http.Content
import http.Method.GET
import http.Response
import http.Status
import http.engine.TestCertificates
import http.jwt.JwksOrThrow
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.SigningKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class JwksOverTlsTest {
    @Test
    fun `the key set of an issuer is read over https`() = runTest(timeout = 60.seconds) {
        withContext(Dispatchers.Default) {
            val key = SigningKey.generate(Algorithm.ES256, kid = "k1")
            val document = """{"keys":[${key.jwk}]}"""
            resourceScope {
                val issuer = nettyServer({ request ->
                    if (request.method == GET && request.path == listOf(".well-known", "jwks.json")) Response(Status.Ok, ["Content-Type" to "application/json"], Content(document))
                    else Response(Status.NotFound)
                }, host = "127.0.0.1", tls = TestCertificates.localhost)
                val keys = JwksOrThrow(nettyClient("https://127.0.0.1:${issuer.port}", trust = listOf(TestCertificates.authority)))
                val claims = JsonObject(mapOf("sub" to JsonPrimitive("ada"), "exp" to JsonPrimitive(9999999999)))
                assertEquals(claims, either { Jwt.verifier<JsonObject>(keys).verify(Jwt.sign(claims, key)) }.getOrNull())
            }
        }
    }
}
