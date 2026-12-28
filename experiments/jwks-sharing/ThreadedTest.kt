package io.github.nomisrev.jwt

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ThreadedTest {
    @Test
    fun `independent threads publish exactly one callback per observed version`() {
        val workers = 8
        val rounds = 100
        val barrier = CyclicBarrier(workers)
        val cache = JwksCache.inMemory()
        val calls = AtomicInteger()
        val commits = AtomicInteger()
        val pool = Executors.newFixedThreadPool(workers)
        try {
            val readers = List(workers) {
                pool.submit {
                    runBlocking {
                        val slot = cache.forIssuer("issuer").open()
                        repeat(rounds) { round ->
                            val before = slot.snapshot()
                            assertEquals(round.toLong(), before.version.revision)
                            // No thread can start the next publication until all have the same snapshot.
                            barrier.await(10, TimeUnit.SECONDS)
                            val result = slot.refresh(before.version, Mode.Refresh) {
                                calls.incrementAndGet().toString()
                            }
                            if (result is RefreshResult.Committed) {
                                commits.incrementAndGet()
                                assertEquals(before.version.next(), result.version)
                            } else {
                                val current = assertIs<RefreshResult.Current>(result).snapshot
                                assertEquals(before.version.next(), current.version)
                                assertEquals((round + 1).toString(), current.value)
                            }
                        }
                    }
                }
            }
            readers.forEach { it.get(30, TimeUnit.SECONDS) }
            assertEquals(rounds, calls.get())
            assertEquals(rounds, commits.get())
        } finally {
            pool.shutdownNow()
        }
    }
}
