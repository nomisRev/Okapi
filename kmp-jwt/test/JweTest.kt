package io.github.nomisrev.jwt

import arrow.core.Either
import arrow.core.raise.either
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The examples of RFC 7516: A.1, and the content of A.3. */
private object Rfc7516 {
    const val A1_KEY = """{"kty":"RSA","n":"oahUIoWw0K0usKNuOR6H4wkf4oBUXHTxRvgb48E-BVvxkeDNjbC4he8rUWcJoZmds2h7M70imEVhRU5djINXtqllXI4DFqcI1DgjT9LewND8MW2Krf3Spsk_ZkoFnilakGygTwpZ3uesH-PFABNIUYpOiN15dsQRkgr0vEhxN92i2asbOenSZeyaxziK72UwxrrKoExv6kc5twXTq4h-QChLOln0_mtUZwfsRaMStPs6mS6XrgxnxbWhojf663tuEQueGC-FCMfra36C9knDFGzKsNa7LZK2djYgyD3JR_MB_4NUJW_TqOQtwHYbxevoJArm-L5StowjzGy-_bq6Gw","e":"AQAB","d":"kLdtIj6GbDks_ApCSTYQtelcNttlKiOyPzMrXHeI-yk1F7-kpDxY4-WY5NWV5KntaEeXS1j82E375xxhWMHXyvjYecPT9fpwR_M9gV8n9Hrh2anTpTD93Dt62ypW3yDsJzBnTnrYu1iwWRgBKrEYY46qAZIrA2xAwnm2X7uGR1hghkqDp0Vqj3kbSCz1XyfCs6_LehBwtxHIyh8Ripy40p24moOAbgxVw3rxT_vlt3UVe4WO3JkJOzlpUf-KTVI2Ptgm-dARxTEtE-id-4OJr0h-K-VFs3VSndVTIznSxfyrj8ILL6MG_Uv8YAu7VILSB3lOW085-4qE3DzgrTjgyQ","p":"1r52Xk46c-LsfB5P442p7atdPUrxQSy4mti_tZI3Mgf2EuFVbUoDBvaRQ-SWxkbkmoEzL7JXroSBjSrK3YIQgYdMgyAEPTPjXv_hI2_1eTSPVZfzL0lffNn03IXqWF5MDFuoUYE0hzb2vhrlN_rKrbfDIwUbTrjjgieRbwC6Cl0","q":"wLb35x7hmQWZsWJmB_vle87ihgZ19S8lBEROLIsZG4ayZVe9Hi9gDVCOBmUDdaDYVTSNx_8Fyw1YYa9XGrGnDew00J28cRUoeBB_jKI1oma0Orv1T9aXIWxKwd4gvxFImOWr3QRL9KEBRzk2RatUBnmDZJTIAfwTs0g68UZHvtc","dp":"ZK-YwE7diUh0qR1tR7w8WHtolDx3MZ_OTowiFvgfeQ3SiresXjm9gZ5KLhMXvo-uz-KUJWDxS5pFQ_M0evdo1dKiRTjVw_x4NyqyXPM5nULPkcpU827rnpZzAJKpdhWAgqrXGKAECQH0Xt4taznjnd_zVpAmZZq60WPMBMfKcuE","dq":"Dq0gfgJ1DdFGXiLvQEZnuKEN0UUmsJBxkjydc3j4ZYdBiMRAy86x0vHCjywcMlYYg4yoC4YZa9hNVcsjqA3FeiL19rk8g6Qn29Tt0cj8qqyFpz9vNDBUfCAiJVeESOjJDZPYHdHY8v1b-o-Z2X5tvLx-TCekf7oxyeKDUqKWjis","qi":"VIMpMYbPf47dT1w_zDUXfPimsSegnMOA1zTaX7aGk_8urY6R8-ZW1FxU7AlWAyLWybqq6t16VFd7hQd0y6flUK4SlOydB61gwanOsXGOAOv82cHq0E3eL4HrtZkUuKvnPrMnsUUFlfUdybVzxyjz9JF_XyaY14ardLSjf4L_FNY"}"""
    const val A1_TOKEN = "eyJhbGciOiJSU0EtT0FFUCIsImVuYyI6IkEyNTZHQ00ifQ.OKOawDo13gRp2ojaHV7LFpZcgV7T6DVZKTyKOMTYUmKoTCVJRgckCL9kiMT03JGeipsEdY3mx_etLbbWSrFr05kLzcSr4qKAq7YN7e9jwQRb23nfa6c9d-StnImGyFDbSv04uVuxIp5Zms1gNxKKK2Da14B8S4rzVRltdYwam_lDp5XnZAYpQdb76FdIKLaVmqgfwX7XWRxv2322i-vDxRfqNzo_tETKzpVLzfiwQyeyPGLBIO56YJ7eObdv0je81860ppamavo35UgoRdbYaBcoh9QcfylQr66oc6vFWXRcZ_ZT2LawVCWTIy3brGPi6UklfCpIMfIjf7iGdXKHzg.48V1_ALb6US04U3b.5eym8TW_c8SuK0ltJ3rpYIzOeDQz7TALvtu6UG9oMo4vpzs9tX_EFShS8iB7j6jiSdiwkIr3ajwQzaBtQD_A.XFBoMYUZodetZdvTiFvSkQ"
    const val A1_PLAINTEXT = "The true sign of intelligence is not knowledge but imagination."

    val A3_CONTENT_KEY: ByteArray = byteArrayOf(4, -45, 31, -59, 84, -99, -4, -2, 11, 100, -99, -6, 63, -86, 106, -50, 107, 124, -44, 45, 111, 107, 9, -37, -56, -79, 0, -16, -113, -100, 44, -49)
    const val A3_HEADER = "eyJhbGciOiJBMTI4S1ciLCJlbmMiOiJBMTI4Q0JDLUhTMjU2In0"
    const val A3_IV = "AxY8DCtDaGlsbGljb3RoZQ"
    const val A3_CIPHERTEXT = "KDlTtXchhZTGufMYmOYGS4HffxPSUrfmqCHXaI9wOGY"
    const val A3_TAG = "U0m_YmjN04DJvceFICbCVQ"
    const val A3_PLAINTEXT = "Live long and prosper."
}

class JweTest {
    private suspend fun DecryptionKey.read(token: String): Either<JwtProblem, String> = either { decrypt(token) }

    @Test
    fun `the example of the specification is decrypted`() = runTest {
        val key = DecryptionKey.jwk(Rfc7516.A1_KEY, KeyEncryption.RsaOaep)
        assertEquals(Either.Right(Rfc7516.A1_PLAINTEXT), key.read(Rfc7516.A1_TOKEN))
        assertEquals(["kty", "use", "alg", "n", "e"], key.jwk.keys.toList())
        assertEquals("RSA-OAEP", key.jwk.string("alg"))
    }

    @Test
    fun `the content of the example with AES CBC and an HMAC is opened and a changed one is not`() = runTest {
        suspend fun open(ciphertext: String = Rfc7516.A3_CIPHERTEXT, tag: String = Rfc7516.A3_TAG, header: String = Rfc7516.A3_HEADER) = opened(
            ContentEncryption.A128CbcHs256, Rfc7516.A3_CONTENT_KEY, base64.decode(Rfc7516.A3_IV), base64.decode(ciphertext), base64.decode(tag), header.encodeToByteArray(),
        )
        assertEquals(Rfc7516.A3_PLAINTEXT, open().decodeToString())
        assertFailsWith<IllegalArgumentException> { open(tag = "U0m_YmjN04DJvceFICbCVA") }
        assertFailsWith<IllegalArgumentException> { open(tag = "U0m_YmjN04DJvQ") }
        assertFailsWith<IllegalArgumentException> { open(ciphertext = "L" + Rfc7516.A3_CIPHERTEXT.drop(1)) }
        assertFailsWith<IllegalArgumentException> { open(header = Rfc7516.A3_HEADER.dropLast(1) + "1") }
    }

    @Test
    fun `what is encrypted for a key is read by that key in every algorithm`() = runTest {
        for (algorithm in KeyEncryption.entries) {
            val key = DecryptionKey.generate(algorithm, kid = "k1")
            for (encryption in ContentEncryption.entries) {
                val token = Jwt.encrypt("a.b.c", key.jwk, encryption)
                val header = parser.parseToJsonElement(base64.decode(token.substringBefore('.')).decodeToString()).jsonObject
                assertEquals([algorithm.text, encryption.text, "JWT", "k1"], ["alg", "enc", "cty", "kid"].map { header.string(it) })
                assertEquals(Either.Right("a.b.c"), key.read(token), "$algorithm $encryption")
            }
        }
    }

    @Test
    fun `a token that is changed or is for another key is not decrypted and why is not said`() = runTest {
        val key = DecryptionKey.generate()
        val other = DecryptionKey.generate()
        for (encryption in [ContentEncryption.A256Gcm, ContentEncryption.A128CbcHs256]) {
            val parts = Jwt.encrypt("a.b.c", key.jwk, encryption).split('.')
            fun changed(index: Int): String = parts.mapIndexed { at, part -> if (at == index) (if (part[0] == 'A') "B" else "A") + part.drop(1) else part }.joinToString(".")
            for (index in 1..4) assertEquals(Either.Left(JwtProblem.NotDecrypted), key.read(changed(index)), "$encryption part $index")
            assertEquals(Either.Left(JwtProblem.NotDecrypted), other.read(parts.joinToString(".")))
            // A tag that is cut short is not a tag that holds.
            assertEquals(Either.Left(JwtProblem.NotDecrypted), key.read((parts.take(4) + parts[4].take(11)).joinToString(".")))
        }
    }

    @Test
    fun `a token that is not a JWE for this key is refused before anything is decrypted`() = runTest {
        val key = DecryptionKey.generate()
        val parts = Jwt.encrypt("a.b.c", key.jwk).split('.')
        fun headed(vararg members: Pair<String, String>): String {
            val header = JsonObject(mapOf("alg" to "RSA-OAEP-256", "enc" to "A256GCM").mapValues { JsonPrimitive(it.value) } + members.map { (name, value) -> name to JsonPrimitive(value) })
            return (listOf(part(header.toString())) + parts.drop(1)).joinToString(".")
        }
        assertEquals(Either.Left(JwtProblem.Malformed), key.read("a.b.c"))
        assertEquals(Either.Left(JwtProblem.Malformed), key.read(parts.joinToString(".") + ".x"))
        assertEquals(Either.Left(JwtProblem.Malformed), key.read((listOf("e30") + parts.drop(1)).joinToString(".").replace("e30", "!")))
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("RSA1_5")), key.read(headed("alg" to "RSA1_5")))
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("RSA-OAEP")), key.read(headed("alg" to "RSA-OAEP")))
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("A192GCM")), key.read(headed("enc" to "A192GCM")))
        assertEquals(Either.Left(JwtProblem.AlgorithmNotAllowed("zip \"DEF\"")), key.read(headed("zip" to "DEF")))
        assertEquals(Either.Left(JwtProblem.Malformed), key.read(headed("crit" to "x")))
    }

    @Test
    fun `a key that is not a private RSA key for encryption is refused when it is described`() {
        fun with(vararg members: Pair<String, String>): String =
            JsonObject(parser.parseToJsonElement(Rfc7516.A1_KEY).jsonObject + members.map { (name, value) -> name to JsonPrimitive(value) }).toString()
        assertFailsWith<IllegalArgumentException> { DecryptionKey.jwk(with("use" to "sig")) }
        assertFailsWith<IllegalArgumentException> { DecryptionKey.jwk(with("alg" to "RSA1_5")) }
        assertFailsWith<IllegalArgumentException> { DecryptionKey.jwk(with("alg" to "RSA-OAEP"), KeyEncryption.RsaOaep256) }
        assertFailsWith<IllegalArgumentException> { DecryptionKey.jwk(with("kty" to "EC")) }
        assertFailsWith<IllegalArgumentException> { DecryptionKey.jwk(JsonObject(parser.parseToJsonElement(Rfc7516.A1_KEY).jsonObject - "d").toString()) }
        // The key of RFC 7515, A.2 has 2048 bits; one of 1024 has not.
        assertFailsWith<IllegalArgumentException> { DecryptionKey.jwk(with("n" to "AQAB".repeat(40))) }
        assertEquals(KeyEncryption.RsaOaep, DecryptionKey.jwk(with("alg" to "RSA-OAEP", "use" to "enc", "kid" to "a")).algorithm)
    }
}
