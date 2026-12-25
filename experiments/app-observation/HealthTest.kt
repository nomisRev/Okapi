package observation

import http.*
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class HealthTest {
    @Test
    fun `scheduled checks start unready and share one sample across callers`() = runTest {
        var calls = 0
        val first = CompletableDeferred<Boolean>()
        val database = Readiness("database", every = 1.minutes) {
            if (++calls == 1) first.await() else false
        }
        application { health(database) }.test {
            val client = contextOf<HttpClient>()
            val ready = Request(Method.GET, ["health", "ready"])
            assertEquals(Status.ServiceUnavailable, client(ready).status)
            first.complete(true)
            testScheduler.runCurrent()
            repeat(3) { assertEquals(Status.Ok, client(ready).status) }
            assertEquals(1, calls)
            testScheduler.advanceTimeBy(60_001)
            assertEquals(Status.ServiceUnavailable, client(ready).status)
            assertEquals(2, calls)
        }
        testScheduler.advanceTimeBy(60_001)
        assertEquals(2, calls)
    }

    @Test
    suspend fun `readiness follows the feature while liveness stays up`() {
        var fresh = false
        val cache = Readiness("directory") { fresh }
        val app = application { health(cache) }
        app.test {
            val client = contextOf<HttpClient>()
            val ready = Request(Method.GET, ["health", "ready"])
            assertEquals(Status.ServiceUnavailable, client(ready).status)
            assertEquals(Status.Ok, client(Request(Method.GET, ["health", "live"])).status)
            fresh = true
            assertEquals(Status.Ok, client(ready).status)
        }
    }

    @Test
    suspend fun `one timed out or broken check cannot hide another`() {
        val stuck = Readiness("stuck", 50.milliseconds) { awaitCancellation() }
        val broken = Readiness("broken") { error("detail") }
        val good = Readiness("good") { true }
        application { health(stuck, broken, good) }.test {
            val response = contextOf<HttpClient>()(Request(Method.GET, ["health", "ready"]))
            assertEquals(Status.ServiceUnavailable, response.status)
            assertEquals("""{"serving":true,"stuck":false,"broken":false,"good":true}""", response.body.decodeToString())
        }
        assertFailsWith<IllegalArgumentException> { application { health(good, good) }.test {} }
    }

    private val readyRequest = Request(Method.GET, ["health", "ready"])

    @Test
    fun `an internal timeout is one failed sample and the worker retries`() = runTest {
        var count = 0
        val check = Readiness("cache", every = 1.seconds) {
            if (++count == 1) withTimeout(10) { awaitCancellation() }
            true
        }
        application { health(check) }.test {
            val client = contextOf<HttpClient>()
            testScheduler.advanceTimeBy(100)
            assertEquals(Status.ServiceUnavailable, client(readyRequest).status)
            testScheduler.advanceTimeBy(1100)
            assertEquals(Status.Ok, client(readyRequest).status)
            assertEquals(2, count)
        }
    }

    @Test
    fun `a check which blocks past the deadline cannot publish success`() = runTest {
        val check = Readiness("cache", timeout = 20.milliseconds, every = 1.seconds) {
            Thread.sleep(60)
            true
        }
        application { health(check) }.test {
            testScheduler.runCurrent()
            assertEquals(Status.ServiceUnavailable, contextOf<HttpClient>()(readyRequest).status)
        }
    }

    @Test
    fun `a one shot timeout returns unavailable and disconnect cancels a pending check`() = runTest {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        var first = true
        val check = Readiness("cache") {
            if (first) {
                first = false
                withTimeout(10) { awaitCancellation() }
            }
            try {
                started.complete(Unit)
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        application { health(check) }.test {
            val client = contextOf<HttpClient>()
            assertEquals(Status.ServiceUnavailable, client(readyRequest).status)
            coroutineScope {
                val request = launch { client(readyRequest) }
                started.await()
                request.cancelAndJoin()
                testScheduler.runCurrent()
                kotlin.test.assertTrue(stopped.isCompleted)
            }
        }
    }
}
