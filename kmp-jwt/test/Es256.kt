package io.github.nomisrev.jwt

import arrow.core.raise.recover
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Instant

// RFC 7515, A.3. Only the public key and signed example go into the WASI component.
internal const val ES256_JWK = """{"kty":"EC","crv":"P-256","x":"f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU","y":"x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0"}"""
internal const val ES256_TOKEN = "eyJhbGciOiJFUzI1NiJ9.eyJpc3MiOiJqb2UiLA0KICJleHAiOjEzMDA4MTkzODAsDQogImh0dHA6Ly9leGFtcGxlLmNvbS9pc19yb290Ijp0cnVlfQ.DtEhU3ljbEg8L38VWAfUAqOyKAM6-Xx-F4GawxaepmXFCgfTjDxw5djxLa8ISlSApmWQxfKTUJqPP3-Kg6NU1Q"

/** The same public API checks run in JwtTest and the WASI HTTP component. */
internal suspend fun checkEs256() {
    val clock = object : Clock {
        override fun now(): Instant = Instant.fromEpochSeconds(1300819380L - 600)
    }
    val key = Key.jwk(ES256_JWK)
    fun verifier(key: Key, algorithm: Algorithm = Algorithm.ES256) =
        Jwt.verifier<JsonObject>(key, issuers = ["joe"], algorithms = [algorithm], clock = clock)

    suspend fun JwtVerifier<JsonObject>.refuses(case: String, token: String, expected: JwtProblem = JwtProblem.BadSignature) {
        recover({
            verify(token)
            error("Accepted $case")
        }) { problem: JwtProblem -> check(problem == expected) { "$case gave $problem instead of $expected" } }
    }

    val trusted = verifier(key)
    val claims = recover({ trusted.verify(ES256_TOKEN) }) { error("RFC 7515 A.3 failed with $it") }
    check(claims["http://example.com/is_root"] == JsonPrimitive(true))
    // RFC 8725, 3.1. Even a valid signature cannot override the configured algorithms.
    verifier(key, Algorithm.RS256).refuses("excluded ES256", ES256_TOKEN, JwtProblem.AlgorithmNotAllowed("ES256"))

    val encoding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
    val signed = ES256_TOKEN.substringBeforeLast('.')
    val signature = encoding.decode(ES256_TOKEN.substringAfterLast('.'))
    // RFC 7518, 3.4. The signature is the two 32-byte integers R and S in order.
    for (size in [63, 65]) trusted.refuses("$size-byte signature", "$signed.${encoding.encode(signature.copyOf(size))}")
    trusted.refuses("zero signature", "$signed.${encoding.encode(ByteArray(64))}")
    signature[0] = (signature[0].toInt() xor 1).toByte()
    trusted.refuses("changed signature", "$signed.${encoding.encode(signature)}")

    val public = Json.parseToJsonElement(ES256_JWK).jsonObject
    fun with(name: String, value: String) = JsonObject(public + (name to JsonPrimitive(value)))
    // Refuse the algorithm before looking up an unknown key.
    val named = verifier(Key.jwk(with("kid", "known").toString()))
    val header = encoding.encode("""{"alg":"RS256","kid":"unknown"}""".encodeToByteArray())
    named.refuses("excluded RS256", "$header.${ES256_TOKEN.substringAfter('.')}", JwtProblem.AlgorithmNotAllowed("RS256"))

    // RFC 7518, 6.2.1.2–3. Each P-256 coordinate occupies exactly 32 octets.
    val malformed = [
        JsonObject(public - "x"), with("x", encoding.encode(ByteArray(31))),
        with("y", encoding.encode(ByteArray(33))), with("y", "not base64url!"),
        with("crv", "P-384"), with("alg", "ES384"),
    ]
    for (jwk in malformed) {
        try {
            Key.jwk(jwk.toString())
            error("Accepted malformed JWK $jwk")
        } catch (_: IllegalArgumentException) {
            // The description itself was refused, before asking a provider for a key.
        }
    }

    // A provider can refuse the point when importing the key or when checking its signature.
    val offCurve = Key.jwk(with("x", encoding.encode(ByteArray(32))).toString())
    verifier(offCurve).refuses("point off P-256", ES256_TOKEN)
}
