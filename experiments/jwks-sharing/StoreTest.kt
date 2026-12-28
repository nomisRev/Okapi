package io.github.nomisrev.jwt

import arrow.core.Either
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration
import kotlin.time.Instant

class StoreTest {
    private val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
    private val joe = Joe("joe", 9999999999, true)
    private val cache = JwksCache.inMemory()
    private val binding = cache.forIssuer("issuer-a")

    @Test
    fun `a newer revision answers a lookup and an exhausted caller cannot start a read`() = runTest {
        val slot = binding.open()
        val cold = slot.snapshot()
        assertNull(cold.value)
        val published = slot.refresh(cold.version, Mode.Refresh) { "first" }
        val version = assertIs<RefreshResult.Committed>(published).version
        val joined = slot.refresh(cold.version, Mode.Refresh) { error("duplicate read") }
        val exhausted = slot.refresh(version, Mode.JoinOnly) { error("no credits") }
        assertEquals("first", assertIs<RefreshResult.Current>(joined).snapshot.value)
        assertEquals(version, assertIs<RefreshResult.Current>(exhausted).snapshot.version)
        val unchanged = slot.refresh(version, Mode.IfIdle) { "first" }
        assertEquals(version.next(), assertIs<RefreshResult.Committed>(unchanged).version)
    }

    @Test
    fun `unreadable or misrouted state never triggers a cold issuer read`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        var calls = 0
        fun keys(target: JwksCache.Binding) = Jwks.revalidating(
            clock = clock, sharing = Jwks.Sharing(target, "test") { error("no validator") },
        ) {
            calls++
            Jwks.Update(jwkSet(key))
        }
        keys(binding).readOrThrow()
        val broken = cache.forIssuer("broken")
        val slot = broken.open()
        assertIs<RefreshResult.Committed>(slot.refresh(slot.snapshot().version, Mode.Refresh) { "invalid" })
        val misrouted = JwksCache { binding.open() }.forIssuer("issuer-b")
        val offline = JwksCache { error("offline") }.forIssuer("issuer-a")
        for (target in [broken, misrouted, offline]) {
            assertIs<JwtProblem.KeysUnavailable>(Jwt.verifier<Joe>(keys(target), clock = clock).read(token).leftOrNull())
            assertFailsWith<IllegalStateException> { keys(target).readOrThrow() }
        }
        assertEquals(1, calls)
    }

    @Test
    fun `snapshots omit issuer extensions and failure details while restoring usable public keys`() = runTest {
        val key = SigningKey.generate(Algorithm.ES256, kid = "first")
        val token = Jwt.sign(joe, key)
        val missing = Jwt.sign(joe, SigningKey.generate(Algorithm.ES256, kid = "second"))
        val public = jwkSet(key).getValue("keys").jsonArray.single().jsonObject
        val body = buildJsonObject {
            putJsonArray("keys") {
                addJsonObject {
                    public.forEach { [name, value] -> put(name, value) }
                    put("d", "excluded-private-field")
                    put("extension", "excluded-extension")
                }
            }
        }
        var calls = 0
        fun verifier() = Jwt.verifier<Joe>(Jwks.revalidating(
            clock = clock, maxAge = Duration.INFINITE, sharing = Jwks.Sharing(binding, "test") { error("no validator") },
        ) {
            if (++calls > 1) error("excluded-error-detail")
            Jwks.Update(body)
        }, clock = clock)
        assertEquals(Either.Right(joe), verifier().read(token))
        assertIs<JwtProblem.KeysUnavailable>(verifier().read(missing).leftOrNull())
        assertEquals(Either.Right(joe), verifier().read(token))
        assertEquals(2, calls)
        val stored = binding.open().snapshot()
        assertEquals(2L, stored.version.revision)
        assertFalse("excluded-" in checkNotNull(stored.value))
    }
}
