package http.oauth

import http.Authentication
import http.Bound
import http.Endpoint
import http.HttpClient
import http.Method.GET
import http.Origin
import http.Request
import http.Response
import http.Security
import http.Status
import http.case
import http.clientCredentials
import http.invoke
import http.ok
import http.routes
import http.secured
import http.server
import http.text
import io.github.nomisrev.jwt.Algorithm
import io.github.nomisrev.jwt.SigningKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest

class DPoPServerNonceTest {
    private val clock = object : Clock {
        var instant = Instant.parse("2026-12-25T12:00:00Z")
        override fun now(): Instant = instant
    }
    private val origin = "https://api.example.com"
    private val oauth = Security.oauth2(clientCredentials("https://id.example.com/token"))
    private val nonces = DPoPNonces.inMemory(rotateEvery = 30.seconds)

    private fun resource(
        vararg tokens: Pair<String, String?>,
        at: String = origin,
        policy: DPoPNonces = nonces,
        seen: SeenOnce = SeenOnce.inMemory(),
        onCall: () -> Unit = {},
    ): HttpClient {
        val keys = tokens.toMap()
        val security = oauth.protectedResource(at).dpop(orBearer = true, nonces = policy, seen = seen, clock = clock)
        val auth = Authentication(security, scopes = { _: String -> ["read"] }) { token ->
            if (token !in keys) raise(Status.Unauthorized)
            Bound(token, keys[token])
        }
        val users = Endpoint(GET, "users", ok(text()), case(Status.Unauthorized)).secured(security, "read")
        return HttpClient(routes(users.server(auth) { name -> onCall(); name }))
    }

    private suspend fun signer() = Proofs(SigningKey.generate(Algorithm.ES256), clock)

    private suspend fun Proofs.request(nonce: String? = null, token: String = "bound", at: String = origin): Request =
        Request(GET, ["users"], headers = ["Authorization" to "DPoP $token", "DPoP" to proof("GET", "$at/users", token, nonce)])

    private fun Response.nonce(status: Status): String {
        assertEquals(status, this.status)
        if (status == Status.Unauthorized) assertTrue(headers.asksDPoPNonce())
        assertTrue("no-store" in headers.all("Cache-Control"))
        return assertNotNull(headers.dpopNonce())
    }

    private fun Response.invalidProof() {
        assertEquals(Status.Unauthorized, status)
        assertTrue("error=\"invalid_dpop_proof\"" in headers.all("WWW-Authenticate").single())
        assertNull(headers["DPoP-Nonce"])
    }

    @Test
    fun `a previous nonce overlaps rotation but expires from the time it was issued`() = runTest {
        val mine = signer()
        var calls = 0
        val api = resource("bound" to mine.thumbprint()) { calls++ }
        val initial = mine.request()
        val first = api(initial).nonce(Status.Unauthorized)
        api(initial).invalidProof()
        assertEquals(first, api(mine.request("wrong")).nonce(Status.Unauthorized))
        assertEquals(0, calls)
        clock.instant += 40.seconds
        val second = api(mine.request(first)).nonce(Status.Ok)
        assertNotEquals(first, second)
        clock.instant += 19.seconds
        assertEquals(second, api(mine.request(first)).nonce(Status.Ok))
        clock.instant += 1.seconds
        assertEquals(second, api(mine.request(first)).nonce(Status.Unauthorized))
        assertEquals(second, api(mine.request(second)).nonce(Status.Ok))
        assertEquals(3, calls)
    }

    @Test
    fun `concurrent requests can share a nonce but the same proof succeeds once`() = runTest {
        val mine = signer()
        val api = resource("bound" to mine.thumbprint())
        val nonce = api(mine.request()).nonce(Status.Unauthorized)
        val first = mine.request(nonce)
        val other = mine.request(nonce)
        val answers = [first, first, other].map { async(Dispatchers.Default) { api(it) } }.awaitAll()
        assertEquals(2, answers.count { it.status == Status.Ok })
        answers.single { it.status != Status.Ok }.invalidProof()
        assertEquals(nonce, answers.last().nonce(Status.Ok))
        clock.instant += 60.seconds
        api(first).invalidProof()
    }

    @Test
    fun `only a verified key gets a nonce for its own origin`() = runTest {
        val mine = signer()
        val other = signer()
        val api = resource("bound" to mine.thumbprint(), "other" to other.thumbprint(), "plain" to null)
        api(other.request()).invalidProof()
        val bearer = api(Request(GET, ["users"], headers = ["Authorization" to "Bearer plain"]))
        assertEquals(Status.Ok, bearer.status)
        assertNull(bearer.headers["DPoP-Nonce"])
        val first = api(mine.request()).nonce(Status.Unauthorized)
        assertNotEquals(first, api(other.request(first, "other")).nonce(Status.Unauthorized))
        val elsewhere = "$origin:8443"
        val second = resource("bound" to mine.thumbprint(), at = elsewhere)
        assertNotEquals(first, second(mine.request(first, at = elsewhere)).nonce(Status.Unauthorized))
        assertEquals(first, api(mine.request(first)).nonce(Status.Ok))
    }

    @Test
    fun `HTTP retries once and remembers each proof ID for the entire nonce lifetime`() = runTest {
        val mine = signer()
        val key = mine.thumbprint()
        val expires = clock.instant + 300.seconds
        val policy = DPoPNonces { api, thumbprint, _ ->
            assertEquals(Origin(origin), api)
            assertEquals(key, thumbprint)
            DPoPNonces.Window("test-nonce", expires)
        }
        val memory = SeenOnce.inMemory()
        val seen = object : SeenOnce by memory {
            override suspend fun first(id: String, now: Instant, until: Instant): Boolean {
                assertEquals(expires, until)
                return memory.first(id, now, until)
            }
        }
        var calls = 0
        val api = resource("bound" to key, policy = policy, seen = seen) { calls++ }
        var attempts = 0
        repeat(2) {
            val response = mine.send({ attempts++; api(it) }, Request(GET, ["users"]), Origin(origin), "bound")
            assertEquals("test-nonce", response.nonce(Status.Ok))
        }
        assertEquals(3, attempts)
        assertEquals(2, calls)
    }

    @Test
    fun `a reusable nonce needs replay protection and a finite positive rotation interval`() {
        assertFailsWith<IllegalArgumentException> { DPoPNonces.Window("bad nonce", clock.instant + 1.seconds) }
        assertFailsWith<IllegalArgumentException> { oauth.protectedResource(origin).dpop(seen = null, nonces = nonces) }
        assertFailsWith<IllegalArgumentException> { DPoPNonces.inMemory(rotateEvery = Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { DPoPNonces.inMemory(rotateEvery = Duration.INFINITE) }
    }
}
