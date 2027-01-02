package http.netty

import arrow.core.raise.either
import arrow.fx.coroutines.resourceScope
import http.Content
import http.Method.GET
import http.Response
import http.Status
import http.engine.TestCertificates
import http.jwt.Jwks
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.SigningKey
import java.util.concurrent.atomic.AtomicInteger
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
            val reads = AtomicInteger()
            resourceScope {
                val issuer = nettyServer({ request ->
                    when {
                        request.method != GET || request.path != [".well-known", "jwks.json"] -> Response(Status.NotFound)
                        reads.incrementAndGet() == 1 -> Response(Status.Ok, ["Content-Type" to "application/json", "ETag" to "\"one\""], Content(document))
                        request.headers["If-None-Match"] == "\"one\"" && request.headers["Cache-Control"] == "no-cache" ->
                            Response(Status.NotModified, ["ETag" to "\"one\""])
                        else -> Response(Status.BadRequest)
                    }
                }, host = "127.0.0.1", tls = TestCertificates.localhost)
                val keys = Jwks(nettyClient("https://127.0.0.1:${issuer.port}", trust = [TestCertificates.authority]))
                val claims = JsonObject(mapOf("sub" to JsonPrimitive("ada"), "exp" to JsonPrimitive(9999999999)))
                keys.readOrThrow()
                keys.readOrThrow()
                assertEquals(2, reads.get())
                assertEquals(claims, either { Jwt.verifier<JsonObject>(keys).verify(Jwt.sign(claims, key)) }.getOrNull())
            }
        }
    }
}
