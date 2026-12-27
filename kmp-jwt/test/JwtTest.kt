package io.github.nomisrev.jwt

import arrow.core.Either
import arrow.core.raise.either
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal class Now(var instant: Instant) : Clock {
    override fun now(): Instant = instant
}

internal suspend fun <C> JwtVerifier<C>.read(token: String): Either<JwtProblem, C> = either { verify(token) }

/** A part of a token that says [text]. */
internal fun part(text: String): String = base64.encode(text.encodeToByteArray())

/** The claims of the examples of RFC 7515. */
@Serializable
data class Joe(val iss: String, val exp: Long, @SerialName("http://example.com/is_root") val root: Boolean)

class JwtTest {
    @Serializable
    data class Claims(val iss: String, val sub: String, val exp: Long, val nbf: Long? = null, val aud: List<String> = [])

    @Serializable
    data class OneAudience(val iss: String, val aud: String)

    @Serializable
    data class Proof(val jti: String)

    private val expires = Instant.fromEpochSeconds(1300819380)
    private val then = Now(expires - 10.minutes)
    private val joe = Joe("joe", 1300819380, true)

    private val hs256 = Key.secret(Algorithm.HS256, base64.decode(parser.parseToJsonElement(Rfc7515.A1_KEY).jsonObject.string("k")!!))
    private val rs256 = Key.jwk(Rfc7515.A2_KEY)
    private val es256 = Key.jwk(Rfc7515.A3_KEY)

    private fun joes(keys: KeySource, clock: Clock = then) = Jwt.verifier<Joe>(keys, issuers = ["joe"], clock = clock)

    private fun with(key: String, vararg members: Pair<String, String>): String =
        JsonObject(parser.parseToJsonElement(key).jsonObject + members.map { [name, value] -> name to JsonPrimitive(value) }).toString()

    @Test
    fun `a rule on the claims refuses a token and names the claim`() = runTest {
        val verifier = joes(hs256).require("iss") { it.iss == "joe" }.require("http://example.com/is_root") { !it.root }
        assertEquals(Either.Left(JwtProblem.ClaimRefused("http://example.com/is_root")), verifier.read(Rfc7515.A1_TOKEN))
        assertEquals(Either.Right(joe), joes(hs256).require("iss") { it.iss == "joe" }.read(Rfc7515.A1_TOKEN))
        // A rule is asked of a token that holds, and not before: one that has expired is told as that.
        val late = joes(hs256, Now(expires + 10.minutes)).require("iss") { false }
        assertEquals(Either.Left(JwtProblem.Expired(expires)), late.read(Rfc7515.A1_TOKEN))
    }

    @Test
    fun `ES256 verifies the public example and refuses invalid keys and signatures`() = runTest { checkEs256() }

    @Test
    fun `RS256 verifies the public example and refuses invalid signatures`() = runTest { checkRs256() }

    @Test
    fun `the examples of the specification verify`() = runTest {
        assertEquals(Either.Right(joe), joes(hs256).read(Rfc7515.A1_TOKEN))
        assertEquals(Either.Right(joe), joes(rs256).read(Rfc7515.A2_TOKEN))
        assertEquals(Either.Right(joe), joes(es256).read(Rfc7515.A3_TOKEN))
        // The example of ES512 signs the text "Payload", which is a JWS and not a JWT.
        val payload: Either<JwtProblem, ByteArray> = either { Key.jwk(Rfc7515.A4_KEY).payload(Rfc7515.A4_TOKEN) }
        assertEquals("Payload", payload.getOrNull()?.decodeToString())
        assertEquals(Either.Left(JwtProblem.Malformed), Jwt.verifier<Joe>(Key.jwk(Rfc7515.A4_KEY)).read(Rfc7515.A4_TOKEN))
        // The right key is found among several.
        assertEquals(Either.Right(joe), joes(KeySource(es256, rs256, hs256)).read(Rfc7515.A2_TOKEN))
    }

    @Test
    fun `a token that is not what its key signed is refused`() = runTest {
        // Another token's signature.
        val swapped = Rfc7515.A2_TOKEN.substringBeforeLast('.') + "." + Rfc7515.A3_TOKEN.substringAfterLast('.')
        assertEquals(Either.Left(JwtProblem.BadSignature), joes(rs256).read(swapped))
        // Other claims under the signature.
        val [header, _, signature] = Rfc7515.A3_TOKEN.split('.')
        val forged = "$header.${part("""{"iss":"joe","exp":9999999999,"http://example.com/is_root":true}""")}.$signature"
        assertEquals(Either.Left(JwtProblem.BadSignature), joes(es256).read(forged))
        // A signature of no bytes, and one that is too long.
        assertEquals(Either.Left(JwtProblem.BadSignature), joes(es256).read("$header.${Rfc7515.A3_TOKEN.split('.')[1]}."))
        assertEquals(Either.Left(JwtProblem.BadSignature), joes(es256).read(Rfc7515.A3_TOKEN + "AAAA"))
        // Another key: it has no such algorithm, or it has another `kid`.
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("RS256")), joes(es256).read(Rfc7515.A2_TOKEN))
        val named = Key.jwk(with(Rfc7515.A3_KEY, "kid" to "a"))
        val other = "${part("""{"alg":"ES256","kid":"b"}""")}.${Rfc7515.A3_TOKEN.substringAfter('.')}"
        assertEquals(Either.Left(JwtProblem.UnknownKey("b")), joes(named).read(other))
    }

    @Test
    fun `a text that is not a token is refused before any key is asked`() = runTest {
        val token = Rfc7515.A1_TOKEN
        val [header, payload, signature] = token.split('.')
        val not = mapOf(
            "nothing" to "",
            "two parts" to "$header.$payload",
            "four parts" to "$token.",
            "five parts as an encrypted token has" to "$token.a.b",
            "periods and nothing else" to ".".repeat(100_000),
            "a space before" to " $token",
            "a line break after" to "$token\n",
            "a header that is not base64url" to "!$header.$payload.$signature",
            "the other alphabet of base64" to "$header.$payload.${signature.replace('-', '+').replace('_', '/')}",
            "padding" to "$header.$payload.$signature=",
            // The last character has two bits that are no part of the signature: `k` and `l` would be the same bytes.
            "bits after the last byte" to token.dropLast(1) + "l",
            "a header that is not JSON" to "${part("alg=HS256")}.$payload.$signature",
            "a header that is not an object" to "${part("[\"HS256\"]")}.$payload.$signature",
            "an extension that must be understood" to "${part("""{"alg":"HS256","crit":["b64"],"b64":false}""")}.$payload.$signature",
            "a kid that is not a text" to "${part("""{"alg":"HS256","kid":7}""")}.$payload.$signature",
        )
        assertEquals(true, signature.endsWith("k") && '-' in signature && '_' in signature)
        for ([what, text] in not) assertEquals(Either.Left(JwtProblem.Malformed), joes(hs256).read(text), what)

        // Signed, and its payload is not an object of claims.
        val signer = SigningKey.secret(Algorithm.HS256, ByteArray(32) { it.toByte() })
        assertEquals(Either.Left(JwtProblem.Malformed), joes(signer.verifyingKey).read(Jwt.sign("Payload", signer)))
        assertEquals(Either.Left(JwtProblem.Malformed), joes(signer.verifyingKey).read(Jwt.sign([joe], signer)))
    }

    /** A token of [signer] with these texts as its header and as its claims: the signature is right. */
    private suspend fun signed(signer: SigningKey, header: String, claims: String): String {
        val text = part(header) + "." + part(claims)
        return text + "." + base64.encode(signer.generator.get().generateSignature(text.encodeToByteArray()))
    }

    @Test
    fun `of a name that a header or claims have twice the last one is read`() = runTest {
        val signer = SigningKey.secret(Algorithm.HS256, ByteArray(32) { it.toByte() })
        val verifier = joes(signer.verifyingKey)
        // One of the two ways of RFC 7515, 4: "use a JSON parser that returns only the lexically last duplicate member name".
        fun claims(first: String, last: String) = """{"iss":"$first","exp":1300819380,"http://example.com/is_root":true,"iss":"$last"}"""
        assertEquals(Either.Right(joe), verifier.read(signed(signer, """{"alg":"HS256"}""", claims("mallory", "joe"))))
        assertEquals(Either.Left(JwtProblem.WrongIssuer("mallory")), verifier.read(signed(signer, """{"alg":"HS256"}""", claims("joe", "mallory"))))
        assertEquals(Either.Right(joe), verifier.read(signed(signer, """{"alg":"none","alg":"HS256"}""", claims("joe", "joe"))))
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("none")), verifier.read(signed(signer, """{"alg":"HS256","alg":"none"}""", claims("joe", "joe"))))
    }

    @Test
    fun `a header or claims that are not JSON are refused`() = runTest {
        val signer = SigningKey.secret(Algorithm.HS256, ByteArray(32) { it.toByte() })
        suspend fun signed(header: String, claims: String): String = signed(signer, header, claims)
        val header = """{"alg":"HS256"}"""
        fun claims(more: String) = """{"iss":"joe","exp":1300819380,"http://example.com/is_root":true$more}"""
        val verifier = joes(signer.verifyingKey)
        assertEquals(Either.Right(joe), verifier.read(signed(header, claims(""))))
        assertEquals(Either.Right(joe), verifier.read(signed("{\"alg\" :\r\n \"HS256\"}", " " + claims(""","note":[1.5e3,"\u0001",null]""") + "\n")))

        // What the parser reads into a tree is not what decides (RFC 7515, 10.12): a member that nothing reads is enough.
        assertEquals(Either.Left(JwtProblem.Malformed), verifier.read(signed("""{"alg":"HS256","note":abc}""", claims(""))))
        for (more in [""","note":abc""", ""","note":01""", ""","note":NaN""", ""","note":0x10""", ""","note":'x'""", ",\"note\":\"a\nb\"", ",\"note\":\"a\u0001b\""]) {
            assertEquals(Either.Left(JwtProblem.Malformed), verifier.read(signed(header, claims(more))), more)
        }
        // A time with a letter after its digits, which was read as a number.
        assertEquals(Either.Left(JwtProblem.Malformed), verifier.read(signed(header, claims(""","nbf":1300818000d"""))))
    }

    @Test
    fun `a header or claims that are not UTF-8 are refused`() = runTest {
        val signer = SigningKey.secret(Algorithm.HS256, ByteArray(32) { it.toByte() })
        fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

        /** A token of [signer] with these bytes as its header and as its claims: the signature is right. */
        suspend fun signed(header: ByteArray, claims: ByteArray): String {
            val text = base64.encode(header) + "." + base64.encode(claims)
            return text + "." + base64.encode(signer.generator.get().generateSignature(text.encodeToByteArray()))
        }

        /** JSON with [inside] as the bytes of the text of a member that nothing reads. */
        fun json(start: String, inside: ByteArray): ByteArray = start.encodeToByteArray() + inside + "\"}".encodeToByteArray()
        val header = """{"alg":"HS256","note":""""
        val claims = """{"iss":"joe","exp":1300819380,"http://example.com/is_root":true,"note":""""
        val verifier = joes(signer.verifyingKey)

        // What is UTF-8 is read, of two bytes and of four.
        val text = "é😀".encodeToByteArray()
        assertEquals(Either.Right(joe), verifier.read(signed(json(header, text), json(claims, text))))

        val not = mapOf(
            "a byte that UTF-8 does not have" to bytes(0xFF),
            "a character that ends before its last byte" to bytes(0xC3),
            "a byte of the middle of a character with no first one" to bytes(0xA9),
            "a longer form of a character than its shortest" to bytes(0xC0, 0x80),
            "half of a surrogate pair" to bytes(0xED, 0xA0, 0x80),
            "a character after the last of Unicode" to bytes(0xF4, 0x90, 0x80, 0x80),
        )
        for ([what, wrong] in not) {
            assertEquals(Either.Left(JwtProblem.Malformed), verifier.read(signed(json(header, wrong), json(claims, text))), "a header with $what")
            assertEquals(Either.Left(JwtProblem.Malformed), verifier.read(signed(json(header, text), json(claims, wrong))), "claims with $what")
        }
    }

    @Test
    fun `a token cannot choose its algorithm`() = runTest {
        // The unsecured token of the specification, appendix A.5.
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("none")), joes(rs256).read(Rfc7515.A5_UNSECURED))
        // The well-known forgery: an HMAC with the public key of the issuer as the secret.
        val forger = SigningKey.secret(Algorithm.HS256, Rfc7515.A2_KEY.encodeToByteArray())
        val forged = Jwt.sign(joe.copy(exp = 9999999999), forger)
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("HS256")), joes(rs256).read(forged))
        // An RSA key without `alg` verifies RS256, or the one algorithm that is said for it: a key is used with one
        // (RFC 8725, 3.1). A key that says its algorithm verifies that one.
        assertEquals([Algorithm.RS256], rs256.algorithms)
        val ps256 = Key.jwk(Rfc7515.A2_KEY, rsa = Algorithm.PS256)
        assertEquals([Algorithm.PS256], ps256.algorithms)
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("RS256")), joes(ps256).read(Rfc7515.A2_TOKEN))
        assertEquals([Algorithm.RS384], Key.jwk(with(Rfc7515.A2_KEY, "alg" to "RS384"), rsa = Algorithm.PS256).algorithms)
        for (other in [Algorithm.ES256, Algorithm.HS256, Algorithm.EdDSA]) {
            val refused = "$other is not an algorithm of an RSA key: RS256, RS384, RS512, PS256, PS384 or PS512."
            assertEquals(refused, assertFailsWith<IllegalArgumentException> { Key.jwk(Rfc7515.A2_KEY, rsa = other) }.message)
            assertEquals(refused, assertFailsWith<IllegalArgumentException> { Key.jwks("""{"keys":[]}""", rsa = other) }.message)
            assertEquals(refused, assertFailsWith<IllegalArgumentException> { Jwks(rsa = other) { "" } }.message)
        }
        assertEquals([Algorithm.ES256], es256.algorithms)

        // A verifier that names its algorithms takes no other, of whatever its keys verify (RFC 8725, 3.1).
        val several = KeySource(es256, rs256, hs256)
        val asymmetric = Jwt.verifier<Joe>(several, algorithms = [Algorithm.ES256, Algorithm.RS256], clock = then)
        assertEquals(Either.Right(joe), asymmetric.read(Rfc7515.A2_TOKEN))
        assertEquals(Either.Right(joe), asymmetric.read(Rfc7515.A3_TOKEN))
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("HS256")), asymmetric.read(Rfc7515.A1_TOKEN))
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("RS256")), Jwt.verifier<Joe>(several, algorithms = [Algorithm.PS256], clock = then).read(Rfc7515.A2_TOKEN))
        // The algorithms of the verifier take away from those of the keys, and add none.
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("RS256")), Jwt.verifier<Joe>(es256, algorithms = [Algorithm.RS256], clock = then).read(Rfc7515.A2_TOKEN))
        // The same for a payload that is not claims.
        val payload: Either<JwtProblem, ByteArray> = either { Key.jwk(Rfc7515.A4_KEY).payload(Rfc7515.A4_TOKEN, algorithms = [Algorithm.ES256]) }
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("ES512")), payload)
        // A token of another algorithm is refused before a key is looked for: the keys of the issuer are not read for it.
        var reads = 0
        val remote = Jwt.verifier<Joe>(Jwks(clock = then) { reads++; """{"keys":[${Rfc7515.A3_KEY}]}""" }, algorithms = [Algorithm.ES256], clock = then)
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("HS256")), remote.read(Rfc7515.A1_TOKEN))
        assertEquals(0, reads)
        assertEquals(Either.Right(joe), remote.read(Rfc7515.A3_TOKEN))
        assertEquals(1, reads)

        // An algorithm is one of the list, in the letters of the list.
        val rest = Rfc7515.A1_TOKEN.substringAfter('.')
        for ([header, said] in ["{}" to null, """{"alg":5}""" to "5", """{"alg":"hs256"}""" to "hs256", """{"alg":"HS256 "}""" to "HS256 ", """{"alg":"RS1"}""" to "RS1"]) {
            assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed(said)), joes(hs256).read("${part(header)}.$rest"), header)
        }
    }

    @Test
    fun `the time and the issuer and the audience are checked after the signature`() = runTest {
        assertEquals(Either.Left(JwtProblem.Expired(expires)), joes(rs256, clock = Clock.System).read(Rfc7515.A2_TOKEN))
        // A clock that is a little off is not a reason to refuse.
        assertEquals(Either.Right(joe), joes(rs256, clock = Now(expires + 20.seconds)).read(Rfc7515.A2_TOKEN))
        assertEquals(Either.Left(JwtProblem.Expired(expires)), joes(rs256, clock = Now(expires + 40.seconds)).read(Rfc7515.A2_TOKEN))
        assertEquals(Either.Left(JwtProblem.Expired(expires)), Jwt.verifier<Joe>(rs256, leeway = 0.seconds, clock = Now(expires)).read(Rfc7515.A2_TOKEN))
        assertEquals(Either.Left(JwtProblem.WrongIssuer("joe")), Jwt.verifier<Joe>(rs256, issuers = ["jane"], clock = then).read(Rfc7515.A2_TOKEN))
        // A token that is not signed by the key is not told what else is wrong with it.
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("RS256")), Jwt.verifier<Joe>(es256, issuers = ["jane"]).read(Rfc7515.A2_TOKEN))

        val signer = SigningKey.generate(Algorithm.ES256, kid = "k1")
        val now = Now(Instant.parse("2026-12-19T12:00:00Z"))
        val claims = Claims("me", "ada", now.instant.epochSeconds + 600, now.instant.epochSeconds + 300, ["a", "b"])
        val token = Jwt.sign(claims, signer)
        fun verifier(audience: String, clock: Clock = Now(now.instant + 5.minutes)) = Jwt.verifier<Claims>(signer.verifyingKey, ["me"], [audience], clock = clock)
        assertEquals(Either.Right(claims), verifier("b").read(token))
        assertEquals(Either.Left(JwtProblem.WrongAudience(["a", "b"])), verifier("c").read(token))
        assertEquals(Either.Left(JwtProblem.NotYetValid(now.instant + 5.minutes)), verifier("a", now).read(token))
        // One audience is a string, and the claims are any class.
        val one = Jwt.sign(OneAudience("me", "a"), signer)
        assertEquals(Either.Right(OneAudience("me", "a")), Jwt.verifier<OneAudience>(signer.verifyingKey, audiences = ["a"], requireExpiry = false).read(one))
        assertEquals(Either.Left(JwtProblem.WrongAudience(["a"])), Jwt.verifier<OneAudience>(signer.verifyingKey, audiences = ["b"], requireExpiry = false).read(one))
        assertEquals(Either.Left(JwtProblem.WrongAudience([])), Jwt.verifier<Joe>(rs256, audiences = ["a"], clock = then).read(Rfc7515.A2_TOKEN))
        assertEquals(Either.Left(JwtProblem.WrongIssuer(null)), Jwt.verifier<JsonObject>(signer.verifyingKey, issuers = ["me"], requireExpiry = false).read(Jwt.sign(mapOf("sub" to "ada"), signer)))
        // A token for an audience is refused by a verifier that names none: it is meant for another service.
        assertEquals(Either.Left(JwtProblem.WrongAudience(["a", "b"])), Jwt.verifier<Claims>(signer.verifyingKey, ["me"], clock = Now(now.instant + 5.minutes)).read(token))
        assertEquals(Either.Left(JwtProblem.WrongAudience(["a"])), Jwt.verifier<OneAudience>(signer.verifyingKey, requireExpiry = false).read(one))
        // A token without one is taken by it.
        assertEquals(Either.Right(joe), Jwt.verifier<Joe>(rs256, clock = then).read(Rfc7515.A2_TOKEN))

        // The signature is right, and the claims are not of the expected class: a claim without a default is one that a token must have.
        assertEquals(true, Jwt.verifier<Claims>(signer.verifyingKey, audiences = ["a"], requireExpiry = false).read(one).leftOrNull() is JwtProblem.WrongClaims)
        // A time can have a fraction, and a time that is not a number is not left unchecked.
        val fraction = Jwt.sign(JsonObject.serializer(), parser.parseToJsonElement("""{"exp":1300819380.5}""").jsonObject, signer)
        assertEquals(Either.Left(JwtProblem.Expired(Instant.fromEpochMilliseconds(1300819380500))), Jwt.verifier<JsonObject>(signer.verifyingKey).read(fraction))
        assertEquals(true, Jwt.verifier<JsonObject>(signer.verifyingKey, clock = then).read(fraction).isRight())
        for (exp in ["\"1300819380\"", "true", "[1]", "{}"]) {
            val odd = Jwt.sign(JsonObject.serializer(), parser.parseToJsonElement("""{"exp":$exp}""").jsonObject, signer)
            assertEquals(Either.Left(JwtProblem.Malformed), Jwt.verifier<JsonObject>(signer.verifyingKey, clock = then).read(odd), exp)
        }
    }

    @Test
    fun `a token issued in the future is refused`() = runTest {
        val signer = SigningKey.generate(Algorithm.EdDSA)
        val now = Now(Instant.parse("2026-12-19T12:00:00Z"))
        suspend fun issued(at: Instant) = Jwt.sign(mapOf("exp" to now.instant.epochSeconds + 3600, "iat" to at.epochSeconds), signer)
        val verifier = Jwt.verifier<Map<String, Long>>(signer.verifyingKey, clock = now)
        assertEquals(true, verifier.read(issued(now.instant - 5.minutes)).isRight())
        // A clock that is a little off is not a reason to refuse.
        assertEquals(true, verifier.read(issued(now.instant + 30.seconds)).isRight())
        val later = now.instant + 31.seconds
        assertEquals(Either.Left(JwtProblem.IssuedInTheFuture(later)), verifier.read(issued(later)))
        assertEquals(true, Jwt.verifier<Map<String, Long>>(signer.verifyingKey, leeway = 1.minutes, clock = now).read(issued(later)).isRight())
    }

    @Test
    fun `a verifier of several issuers and audiences takes a token of any of them`() = runTest {
        val signer = SigningKey.generate(Algorithm.EdDSA)
        val verifier = Jwt.verifier<JsonObject>(signer.verifyingKey, issuers = ["eu", "us"], audiences = ["api", "https://api.example.com"], requireExpiry = false)
        suspend fun token(iss: String, vararg aud: String) = Jwt.sign(JsonObject(mapOf("iss" to JsonPrimitive(iss), "aud" to JsonArray(aud.map(::JsonPrimitive)))), signer)
        assertEquals(true, verifier.read(token("eu", "api")).isRight())
        assertEquals(true, verifier.read(token("us", "https://api.example.com")).isRight())
        // One audience of the verifier in the token is enough: it is for this service, and for others as well.
        assertEquals(true, verifier.read(token("us", "billing", "api")).isRight())
        assertEquals(Either.Left(JwtProblem.WrongIssuer("asia")), verifier.read(token("asia", "api")))
        assertEquals(Either.Left(JwtProblem.WrongAudience(["billing"])), verifier.read(token("eu", "billing")))
        assertEquals(Either.Left(JwtProblem.WrongAudience([])), verifier.read(Jwt.sign(mapOf("iss" to "eu"), signer)))
    }

    @Test
    fun `a token that does not expire is refused unless the verifier takes one`() = runTest {
        val signer = SigningKey.generate(Algorithm.EdDSA)
        val forever = Jwt.sign(mapOf("sub" to "ada"), signer)
        assertEquals(Either.Left(JwtProblem.NoExpiry), Jwt.verifier<Map<String, String>>(signer.verifyingKey).read(forever))
        assertEquals(Either.Right(mapOf("sub" to "ada")), Jwt.verifier<Map<String, String>>(signer.verifyingKey, requireExpiry = false).read(forever))
        // An `exp` of null is no `exp`.
        val nothing = Jwt.sign(mapOf("sub" to "ada", "exp" to null), signer)
        assertEquals(Either.Left(JwtProblem.NoExpiry), Jwt.verifier<Map<String, String?>>(signer.verifyingKey).read(nothing))
        // The signature comes first: a token that is not signed by the key is not told that it does not expire.
        assertEquals(Either.Left(JwtProblem.BadSignature), Jwt.verifier<Map<String, String>>(SigningKey.generate(Algorithm.EdDSA).verifyingKey).read(forever))
    }

    @Test
    fun `a token for one purpose is not taken for another`() = runTest {
        val signer = SigningKey.generate(Algorithm.EdDSA)
        val claims = mapOf("sub" to "ada")
        val access = Jwt.verifier<Map<String, String>>(signer.verifyingKey, type = "at+jwt", requireExpiry = false)
        assertEquals(Either.Right(claims), access.read(Jwt.sign(claims, signer, type = "at+jwt")))
        assertEquals(Either.Right(claims), access.read(Jwt.sign(claims, signer, type = "application/AT+JWT")))
        // What `sign` says without a type is a token of no purpose in particular.
        assertEquals(Either.Left(JwtProblem.WrongType("JWT")), access.read(Jwt.sign(claims, signer)))
        assertEquals(Either.Left(JwtProblem.WrongType(null)), Jwt.verifier<Joe>(rs256, type = "JWT").read(Rfc7515.A2_TOKEN))
        assertEquals(Either.Right(joe), Jwt.verifier<Joe>(hs256, type = "jwt", clock = then).read(Rfc7515.A1_TOKEN))
        // The header of a token of ours.
        val header = base64.decode(Jwt.sign(claims, SigningKey.generate(Algorithm.ES384, kid = "k")).substringBefore('.')).decodeToString()
        assertEquals("""{"alg":"ES384","typ":"JWT","kid":"k"}""", header)
    }

    @Test
    fun `every algorithm signs and verifies`() = runTest {
        val signers = Algorithm.entries.map { SigningKey.generate(it) }
        val claims = Joe("joe", 9999999999, false)
        for (signer in signers) {
            val name = signer.algorithm.name
            val token = Jwt.sign(claims, signer)
            assertEquals(Either.Right(claims), joes(signer.verifyingKey).read(token), name)
            // The key as its issuer publishes it. A secret is not published.
            assertEquals(name.startsWith("HS"), signer.jwk == null, name)
            signer.jwk?.let { published ->
                assertEquals(name, published.string("alg"), name)
                assertEquals(false, "d" in published, name)
                assertEquals(Either.Right(claims), joes(Key.jwk(published.toString())).read(token), name)
            }
            // And no key verifies the token of another.
            for (other in signers) if (other !== signer) assertEquals(true, joes(other.verifyingKey).read(token).isLeft(), "$name by ${other.algorithm}")
        }
        // Another key of the same algorithm.
        for (algorithm in [Algorithm.HS256, Algorithm.ES256, Algorithm.EdDSA]) {
            val token = Jwt.sign(claims, signers.first { it.algorithm == algorithm })
            assertEquals(Either.Left(JwtProblem.BadSignature), joes(SigningKey.generate(algorithm).verifyingKey).read(token), algorithm.name)
        }
        // Each says its `alg`, so what is said for an RSA key without one is not asked.
        val published = Key.jwks(jwkSet(*signers.toTypedArray()).toString(), rsa = Algorithm.PS512)
        val expected: List<Set<Algorithm>> = Algorithm.entries.filter { !it.name.startsWith("HS") }.map { [it] }
        assertEquals(expected, published.map { it.algorithms })
    }

    @Test
    fun `bytes that cannot be a signature or a key do not reach further than a refusal`() = runTest {
        val claims = Joe("joe", 9999999999, false)
        // The bytes of a signature, by algorithm. An RSA key of 2048 bits signs with 256.
        val sizes = mapOf(
            Algorithm.HS256 to 32, Algorithm.HS512 to 64, Algorithm.RS256 to 256, Algorithm.PS256 to 256,
            Algorithm.ES256 to 64, Algorithm.ES384 to 96, Algorithm.ES512 to 132, Algorithm.EdDSA to 64,
        )
        for ([algorithm, size] in sizes) {
            val signer = SigningKey.generate(algorithm)
            val token = Jwt.sign(claims, signer)
            assertEquals(size, base64.decode(token.substringAfterLast('.')).size, algorithm.name)
            val signed = token.substringBeforeLast('.')
            val not = [ByteArray(0), ByteArray(1), ByteArray(size - 1) { 1 }, ByteArray(size + 1) { 1 }, ByteArray(2 * size) { 1 }, ByteArray(size), ByteArray(size) { -1 }, ByteArray(size) { 1 }]
            for (signature in not) {
                val forged = "$signed.${base64.encode(signature)}"
                assertEquals(Either.Left(JwtProblem.BadSignature), joes(signer.verifyingKey).read(forged), "$algorithm with ${signature.size} bytes of ${signature.firstOrNull()}")
            }
            assertEquals(Either.Right(claims), joes(signer.verifyingKey).read(token), algorithm.name)
        }
        // A signature of ECDSA as DER, which is how other formats than a JWS have it, is not the two numbers after each other.
        val der: ByteArray = [0x30, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x01]
        assertEquals(Either.Left(JwtProblem.BadSignature), joes(es256).read(Rfc7515.A3_TOKEN.substringBeforeLast('.') + "." + base64.encode(der)))

        // A key with members of the right size that is not a key: a point that is not on its curve.
        // Whether the platform refuses the key or the signature, the token is refused, and nothing throws.
        val coordinate = base64.encode(ByteArray(32) { 1 })
        val notOnCurve = Key.jwk("""{"kty":"EC","crv":"P-256","x":"$coordinate","y":"$coordinate"}""")
        assertEquals(Either.Left(JwtProblem.BadSignature), joes(notOnCurve).read(Rfc7515.A3_TOKEN))
        // The JDK refuses an RSA key of more than 3072 bits with an exponent of more than 64 bits.
        val modulus = base64.encode(ByteArray(512) { if (it == 0) 0xC1.toByte() else 0x35 })
        val wide = Key.jwk("""{"kty":"RSA","n":"$modulus","e":"${base64.encode(ByteArray(9) { 1 })}"}""")
        val forged = "${Rfc7515.A2_TOKEN.substringBeforeLast('.')}.${base64.encode(ByteArray(512) { 1 })}"
        repeat(2) { assertEquals(Either.Left(JwtProblem.BadSignature), joes(wide).read(forged)) }
    }

    @Test
    fun `a signature of Ed25519 whose S is not below the order of the group is refused`() = runTest {
        // S + L verifies for an implementation that does not check that S < L (RFC 8032, 5.1.7): the token would have
        // two signatures. Every platform refuses it. ECDSA has two as well, (r, s) and (r, n - s), by its mathematics.
        val order = "edd3f55c1a631258d69cf7a2def9de1400000000000000000000000000000010".chunked(2).map { it.toInt(16) }
        repeat(5) {
            val key = SigningKey.generate(Algorithm.EdDSA)
            val token = Jwt.sign(joe, key)
            val signature = base64.decode(token.substringAfterLast('.'))
            var carry = 0
            for (i in 0 until 32) {
                val sum = (signature[32 + i].toInt() and 0xFF) + order[i] + carry
                signature[32 + i] = sum.toByte()
                carry = sum shr 8
            }
            // S is below L, which is below 2^253, so S + L fits in 32 bytes.
            assertEquals(0, carry)
            assertEquals(Either.Left(JwtProblem.BadSignature), Jwt.verifier<Joe>(key.verifyingKey).read("${token.substringBeforeLast('.')}.${base64.encode(signature)}"))
        }
    }

    @Test
    fun `a key that signs is read from its JWK`() = runTest {
        // The private keys of the examples of the specification sign what their public keys verify.
        val rsa = SigningKey.jwk(Rfc7515.A2_PRIVATE)
        assertEquals(Algorithm.RS256, rsa.algorithm)
        assertEquals(Either.Right(joe), joes(rs256).read(Jwt.sign(joe, rsa)))
        val pss = SigningKey.jwk(Rfc7515.A2_PRIVATE, Algorithm.PS384)
        assertEquals(Either.Right(joe), joes(Key.jwk(Rfc7515.A2_KEY, rsa = Algorithm.PS384)).read(Jwt.sign(joe, pss)))
        val ec = SigningKey.jwk(with(Rfc7515.A3_PRIVATE, "kid" to "a3"))
        assertEquals(Algorithm.ES256 to "a3", ec.algorithm to ec.kid)
        assertEquals(Either.Right(joe), joes(es256).read(Jwt.sign(joe, ec)))
        // And the key that verifies for it is the public key of the example.
        assertEquals(Either.Right(joe), joes(ec.verifyingKey).read(Rfc7515.A3_TOKEN))
        assertEquals("""{"kty":"EC","kid":"a3","use":"sig","alg":"ES256","crv":"P-256","x":"f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU","y":"x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0"}""", ec.jwk.toString())
        val secret = SigningKey.jwk(with(Rfc7515.A1_KEY, "alg" to "HS256"))
        assertEquals(Either.Right(joe), joes(hs256).read(Jwt.sign(joe, secret)))
        // The secret of the example says no `alg`, which a JWK may leave out (RFC 7517, 4.4): the caller says it.
        val named = SigningKey.jwk(Rfc7515.A1_KEY, Algorithm.HS256)
        assertEquals(Algorithm.HS256, named.algorithm)
        assertEquals(Either.Right(joe), joes(hs256).read(Jwt.sign(joe, named)))

        fun refused(block: () -> Unit): String? = assertFailsWith<IllegalArgumentException> { block() }.message
        assertEquals("This JWK is not a key that signs: it is a public key, and a key that signs has its private part.", refused { SigningKey.jwk(Rfc7515.A3_KEY) })
        assertEquals("This key does not sign with RS256: it is a key of the kind EC.", refused { SigningKey.jwk(Rfc7515.A3_PRIVATE, Algorithm.RS256) })
        assertEquals("This key does not sign with ES256: it is a key of the kind RSA.", refused { SigningKey.jwk(Rfc7515.A2_PRIVATE, Algorithm.ES256) })
        assertEquals("This key does not sign with PS256: it says RS256.", refused { SigningKey.jwk(with(Rfc7515.A2_PRIVATE, "alg" to "RS256"), Algorithm.PS256) })
        assertEquals("This JWK is not a key that signs: a secret says its algorithm: HS256, HS384 or HS512.", refused { SigningKey.jwk(Rfc7515.A1_KEY) })
        assertEquals("This JWK is not a key that signs: a secret says its algorithm: HS256, HS384 or HS512.", refused { SigningKey.jwk(Rfc7515.A1_KEY, Algorithm.ES256) })
        assertEquals("This key does not sign with HS384: it says HS256.", refused { SigningKey.jwk(with(Rfc7515.A1_KEY, "alg" to "HS256"), Algorithm.HS384) })
    }

    @Test
    fun `a key that is too small or of no use is refused when it is created`() {
        fun refused(block: () -> Unit): String? = assertFailsWith<IllegalArgumentException> { block() }.message
        assertEquals("A secret for HS256 has 32 bytes or more, and this one has 16.", refused { Key.secret(Algorithm.HS256, ByteArray(16)) })
        assertEquals("A secret for HS512 has 64 bytes or more, and this one has 32.", refused { SigningKey.secret(Algorithm.HS512, ByteArray(32)) })
        assertEquals("RS256 is not an HMAC: a secret is the key of HS256, HS384 or HS512.", refused { Key.secret(Algorithm.RS256, ByteArray(64)) })

        val small = """{"kty":"RSA","kid":"small","n":"${base64.encode(ByteArray(128) { 0x81.toByte() })}","e":"AQAB"}"""
        val almost = """{"kty":"RSA","n":"${base64.encode(ByteArray(256) { 0x7f })}","e":"AQAB"}"""
        val because = "This JWK is not a key that verifies: "
        val useless = [
            small to "it has 1024 bits, and an RSA key has 2048 or more.",
            """{"kty":"RSA","n":"${base64.encode(ByteArray(2049) { 1 })}","e":"AQAB"}""" to "it has 16385 bits, and an RSA key has 16384 or fewer.",
            almost to "it has 2047 bits, and an RSA key has 2048 or more.",
            """{"kty":"RSA","e":"AQAB"}""" to "it has no modulus.",
            with(Rfc7515.A2_KEY, "use" to "enc") to "it is a key for encryption.",
            with(Rfc7515.A2_KEY, "alg" to "RSA-OAEP") to "its algorithm RSA-OAEP is not one for signatures.",
            with(Rfc7515.A2_KEY, "alg" to "ES256") to "its algorithm ES256 is not one of a RSA key.",
            with(Rfc7515.A3_KEY, "alg" to "ES384") to "its algorithm ES384 is not one of a EC key.",
            with(Rfc7515.A3_KEY, "crv" to "secp256k1") to "its curve secp256k1 is not P-256, P-384 or P-521.",
            """{"kty":"OKP","crv":"X25519","x":"AAAA"}""" to "its curve X25519 is not Ed25519.",
            """{"kty":"OKP","crv":"Ed25519","x":"AAAA"}""" to "its x has 3 bytes, and a key of Ed25519 has 32.",
            """{"kty":"EC","crv":"P-256","x":"AAAA","y":"AAAA"}""" to "its x has 3 bytes, and a coordinate of P-256 has 32.",
            """{"kty":"EC","crv":"P-256","x":"f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU"}""" to "it has no y.",
            """{"kty":"EC","crv":"P-256","x":"f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU","y":"not base64url!"}""" to "it has no y.",
            with(Rfc7515.A2_KEY, "e" to "") to "it has no exponent.",
            Rfc7515.A1_KEY to "a secret says its algorithm: HS256, HS384 or HS512.",
            """{"kty":"oct","alg":"HS256","k":"AAAA"}""" to "its secret has 3 bytes, and HS256 needs 32 or more.",
            """{"kty":"XYZ"}""" to "its kty XYZ is not RSA, EC, OKP or oct.",
            """{"kty":"EC","crv":"P-256","x":"AA","y":"AA","key_ops":["sign"]}""" to "its key_ops do not have verify.",
        ]
        for ([key, reason] in useless) assertEquals(because + reason, refused { Key.jwk(key) }, key.take(60))
        assertEquals("A JWK is a JSON object.", refused { Key.jwk("[]") })
        assertEquals("A JWK is a JSON object.", refused { Key.jwk("-----BEGIN PUBLIC KEY-----") })

        // In the document of an issuer such a key is left out, and it is not an error: the issuer may use it for something else.
        val document = """{"keys":[$small,${with(Rfc7515.A2_KEY, "kid" to "good")},{"kty":"XYZ","kid":"x"},{"kty":"RSA","use":"enc","kid":"e","n":"AQAB","e":"AQAB"},7]}"""
        assertEquals(["good"], Key.jwks(document).map { it.kid })
        assertEquals("A JWKS document has its keys under \"keys\".", refused { Key.jwks(Rfc7515.A2_KEY) })
    }

    @Test
    fun `the key sets that issuers publish are read`() = runTest {
        // Google, Apple and GitHub say the algorithm of each key. Microsoft does not, and adds members of its own.
        for ([issuer, document, count] in [Triple("google", Published.google, 2), Triple("microsoft", Published.microsoft, 8), Triple("apple", Published.apple, 3), Triple("github", Published.github, 4)]) {
            val keys = Key.jwks(document)
            assertEquals(count, keys.size, issuer)
            for (key in keys) assertEquals([Algorithm.RS256], key.algorithms, issuer)
            // A token with the `kid` of a key and a signature that is not its own.
            val forged = part("""{"alg":"RS256","kid":"${keys.first().kid}"}""") + ".e30." + base64.encode(ByteArray(256))
            assertEquals(Either.Left(JwtProblem.BadSignature), Jwt.verifier<Joe>(KeySource(keys)).read(forged), issuer)
        }
    }

    @Test
    fun `a key has one thumbprint whatever else its text says`() = runTest {
        // Computed apart from this library, from the members that RFC 7638, 3.2 names for each kind of key.
        assertEquals("IsUn6_e04MaShXFIISMp4kG62LWzMIPy_MvSA5pJgX8", SigningKey.jwk(Rfc7515.A2_PRIVATE).thumbprint())
        assertEquals("oKIywvGUpTVTyxMQ3bwIIeQUudfr_CkLMjCE19ECD-U", SigningKey.jwk(Rfc7515.A3_PRIVATE).thumbprint())
        assertEquals("oKIywvGUpTVTyxMQ3bwIIeQUudfr_CkLMjCE19ECD-U", SigningKey.jwk(with(Rfc7515.A3_PRIVATE, "kid" to "k", "use" to "sig")).thumbprint())
        assertFailsWith<IllegalStateException> { SigningKey.secret(Algorithm.HS256, ByteArray(32)).thumbprint() }
    }

    @Test
    fun `a token that carries its key is believed to be of that key and of no other`() = runTest {
        for (algorithm in [Algorithm.ES256, Algorithm.PS256, Algorithm.RS256, Algorithm.EdDSA]) {
            val key = SigningKey.generate(algorithm, "k1")
            val token = Jwt.sign(Proof("p1"), key, "dpop+jwt", carryKey = true)
            val read = either<JwtProblem, SelfSigned<Proof>> { Jwt.selfSigned(token, "dpop+jwt") }.getOrNull()!!
            assertEquals(Proof("p1"), read.claims, algorithm.name)
            assertEquals(key.thumbprint(), read.thumbprint, algorithm.name)
            // The key in the header has no private part, and nothing but what makes it this key.
            val header = parser.parseToJsonElement(base64.decode(token.substringBefore('.')).decodeToString()).jsonObject
            assertEquals(key.jwk!!.keys - setOf("kid", "use", "alg"), header.getValue("jwk").jsonObject.keys, algorithm.name)
            assertEquals(JwtProblem.WrongType("dpop+jwt"), either<JwtProblem, SelfSigned<Proof>> { Jwt.selfSigned(token, "JWT") }.leftOrNull())
            assertEquals(
                JwtProblem.AlgorithmNotAllowed(algorithm.name),
                either<JwtProblem, SelfSigned<Proof>> { Jwt.selfSigned(token, "dpop+jwt", algorithms = setOf(Algorithm.ES512)) }.leftOrNull(),
            )
        }
        val key = SigningKey.generate(Algorithm.ES256)
        val other = SigningKey.generate(Algorithm.ES256)
        val [head, claims, signature] = Jwt.sign(Proof("p1"), key, "dpop+jwt", carryKey = true).split('.')
        fun header(jwk: String?, alg: String = "ES256") = part("""{"alg":"$alg","typ":"dpop+jwt"${jwk?.let { ""","jwk":$it""" }.orEmpty()}}""")
        suspend fun refused(token: String) = either<JwtProblem, SelfSigned<Proof>> { Jwt.selfSigned(token, "dpop+jwt") }.leftOrNull()
        // The key of another, with the signature of this one.
        assertEquals(JwtProblem.BadSignature, refused("${header(other.jwk.toString())}.$claims.$signature"))
        // No key, a key with its private part, a secret, and a key of another kind than the algorithm.
        assertEquals(JwtProblem.UnknownKey(null), refused("${header(null)}.$claims.$signature"))
        assertEquals(JwtProblem.UnknownKey(null), refused("${header(Rfc7515.A3_PRIVATE)}.$claims.$signature"))
        assertEquals(JwtProblem.UnknownKey(null), refused("${header("""{"kty":"oct","alg":"HS256","k":"${base64.encode(ByteArray(32))}"}""", "HS256")}.$claims.$signature"))
        assertEquals(JwtProblem.AlgorithmNotAllowed("RS256"), refused("${header(key.jwk.toString(), "RS256")}.$claims.$signature"))
        assertEquals(JwtProblem.AlgorithmNotAllowed("none"), refused("${header(key.jwk.toString(), "none")}.$claims."))
        assertEquals(JwtProblem.Malformed, refused("not a token"))
        // A token without `jwk` is read as before.
        assertEquals(false, "jwk" in base64.decode(Jwt.sign(Proof("p1"), key).substringBefore('.')).decodeToString())
        assertEquals(true, head.isNotEmpty())
    }
}
