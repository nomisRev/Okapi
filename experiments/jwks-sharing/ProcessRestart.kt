package io.github.nomisrev.jwt

import arrow.core.raise.either
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Run once to write the public record and again in a separate JVM to read it. */
class ProcessRestart {
    @Test
    fun `a retained public record crosses a JVM restart with the original age and credits`() = runTest {
        val path = Path.of(checkNotNull(System.getenv("JWKS_CHECKPOINT")))
        val clock = Now(Instant.parse("2026-12-19T12:00:00Z"))
        val binding = JwksCache.inMemory().forIssuer("issuer")
        val slot = binding.open()
        val action = checkNotNull(System.getenv("JWKS_ACTION"))
        println("Checkpoint $action in JVM ${ProcessHandle.current().pid()}")
        val writing = action == "write"
        if (!writing) {
            val value = Files.readString(path)
            val seeded = slot.refresh(slot.snapshot().version, Mode.Refresh) { value }
            assertIs<RefreshResult.Committed>(seeded)
        }
        var calls = 0
        var restored = false
        val sharing = Jwks.Sharing(binding, "fixture") { validator ->
            assertEquals("v1", validator)
            Jwks.Source {
                restored = true
                calls++
                error("issuer offline")
            }
        }
        val keys = Jwks.revalidating(clock = clock, attempts = 1, sharing = sharing) {
            calls++
            check(writing)
            val key = SigningKey.generate(Algorithm.ES256, kid = "first")
            Jwks.Update(jwkSet(key), validatedAt = clock.now() - 840.seconds, metadata = "v1")
        }
        if (writing) {
            val answer = either { keys.find("first") }
            assertEquals(1, answer.getOrNull()?.keys?.size)
            assertEquals(1, calls)
            Files.writeString(path, checkNotNull(slot.snapshot().value))
        } else {
            clock.instant += 59.seconds
            val known = either { keys.find("first") }
            assertEquals(1, known.getOrNull()?.keys?.size)
            val unknown = either { keys.find("second") }
            assertIs<JwtProblem.KeysUnavailable>(unknown.getOrNull()?.unavailable)
            assertEquals(0, calls)
            clock.instant += 1.seconds
            val expired = either { keys.find("first") }
            assertIs<JwtProblem.KeysUnavailable>(expired.leftOrNull())
            assertTrue(restored)
            assertEquals(1, calls)
        }
    }
}
