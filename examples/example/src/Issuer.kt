package example

import http.Endpoint
import http.HttpHandler
import http.Method.GET
import http.json
import http.ok
import http.routes
import http.server
import io.github.nomisrev.jwt.Jwt
import io.github.nomisrev.jwt.SigningKey
import io.github.nomisrev.jwt.jwkSet
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

const val ISSUER = "https://id.example.com"
const val AUDIENCE = "example-api"

/** The claims of an access token of this API. A claim without a default is one that a token must have. */
@Serializable
data class Access(val iss: String, val aud: String, val sub: String, val exp: Long, val scope: String = "") {
    val scopes: Set<String> get() = scope.split(' ').filterTo(mutableSetOf()) { it.isNotEmpty() }
}

/** A stand-in for the issuer at [ISSUER]: it publishes the key that verifies its tokens, and it signs a token for whoever asks. */
class Issuer(private val key: SigningKey) {
    /** What the host of the issuer answers. */
    val http: HttpHandler = routes(Endpoint(GET, ".well-known/jwks.json", ok(json<JsonObject>())).server { jwkSet(key) })

    suspend fun token(client: String, vararg scopes: String): String {
        val expires = Clock.System.now() + 5.minutes
        return Jwt.sign(Access(ISSUER, AUDIENCE, client, expires.epochSeconds, scopes.joinToString(" ")), key, type = "at+jwt")
    }
}
