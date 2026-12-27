package impl

import arrow.core.raise.withError
import bindings.Environment
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDSA
import http.*
import http.wasi.crypto.installWasiCrypto
import io.github.nomisrev.jwt.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private enum class Refusal(val status: Status) {
    Unauthorized(Status.Unauthorized), Forbidden(Status.Forbidden), Unavailable(Status.ServiceUnavailable)
}

@OptIn(GeneratedApi::class)
private val refusal: Output<Refusal> = oneOf(Refusal.entries.map { only(case(it.status), it) }) { it.ordinal }

private val oauth = Security.oauth2(clientCredentials("https://issuer.example/token"))
private val me = Endpoint(Method.GET, "me", ok(text()), refusal).secured(oauth, "profile")

private fun JsonObject.string(name: String) = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
private class Access(val subject: String, val scopes: Set<String>)

val app: HttpHandler = run {
    val provider = installWasiCrypto()
    // The host chooses the issuer's public key. The token cannot supply a key.
    val key = Environment.getEnvironment().toMap()["VERIFY_JWK"]?.let { jwk ->
        try {
            // Validate the configured point before classifying a caller's token.
            val _ = provider.get(ECDSA).publicKeyDecoder(EC.Curve.P256)
                .decodeFromByteArrayBlocking(EC.PublicKey.Format.JWK, jwk.encodeToByteArray())
            Key.jwk(jwk)
        } catch (_: IllegalArgumentException) {
            null
        }
    }
    // RFC 9068, 4. Check the access token type as well as issuer and audience.
    val verifier = key?.let {
        Jwt.verifier<JsonObject>(
            it, issuers = ["https://issuer.example"], audiences = ["wasi-demo"],
            algorithms = [Algorithm.ES256], type = "at+jwt",
        )
    }
    val auth = Authentication(
        oauth, granted = { it.scopes }, unauthenticated = { Refusal.Unauthorized }, insufficient = { Refusal.Forbidden },
    ) { token ->
        val trusted = verifier ?: raise(Refusal.Unavailable)
        val claims = withError({ _: JwtProblem -> Refusal.Unauthorized }) { trusted.verify(token) }
        val subject = claims.string("sub")?.takeIf { it.isNotEmpty() } ?: raise(Refusal.Unauthorized)
        // RFC 8693, 4.2. The scope claim is a space-separated string.
        val scope = if ("scope" in claims) claims.string("scope") ?: raise(Refusal.Unauthorized) else ""
        Access(subject, scope.split(' ').filterTo(mutableSetOf()) { it.isNotEmpty() })
    }
    routes(me.server(auth) { it.subject })
}
