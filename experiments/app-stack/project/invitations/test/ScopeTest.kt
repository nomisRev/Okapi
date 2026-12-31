package invitations

import arrow.fx.coroutines.ResourceScope
import http.Method.GET
import http.Request
import http.app.applicationScope
import http.routes
import http.toByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** The end of an application when something fails, and when it says that it is ready. These are probes of the two reviews. */
class ScopeTest {
    @Test
    fun `a server whose stop throws leaves no job when the resources go`() = runBlocking {
        var released: String? = null
        var job: Job? = null
        val outcome = runCatching {
            applicationScope {
                install({ "pool" }) { _, _ -> released = if (job!!.isActive) "while the job runs" else "after the job" }
                job = launch { while (isActive) delay(10) }
                serve { contextOf<ResourceScope>().install({ "server" }) { _, _ -> error("the stop of the server failed") } }
            }
        }
        println("SCOPE a stop that throws: ${outcome.exceptionOrNull()}, the pool was released $released, the job is ${if (job!!.isActive) "ACTIVE" else "over"}")
        assertEquals("the stop of the server failed", outcome.exceptionOrNull()?.message)
        assertEquals("after the job", released)
        assertTrue(!job!!.isActive)
    }

    @Test
    fun `a start that fails does not wait for the drain`() = runBlocking {
        val took = measureTime { runCatching { applicationScope<Unit>(drain = 2.seconds) { error("the database is not there") } } }
        println("SCOPE a start that failed with drain = 2 s returned after $took")
        assertTrue(took < 1.seconds)
    }

    @Test
    fun `not ready before it listens and a check that blocks has its limit`() = runBlocking {
        applicationScope {
            ready("slow", limit = 100.milliseconds) { withContext(Dispatchers.IO) { Thread.sleep(1500); true } }
            ready("slow too", limit = 100.milliseconds) { withContext(Dispatchers.IO) { Thread.sleep(1500); true } }
            ready("fine") { true }
            var answer = ""
            val took = measureTime {
                val response = routes(health)(Request(GET, ["health", "ready"]))
                answer = "${response.status.code} ${response.body.toByteString().toByteArray().decodeToString()}"
            }
            println("SCOPE two checks that block for 1.5 s with a limit of 100 ms, in an application that does not listen yet: $answer after $took")
            assertEquals("""503 {"serving":false,"slow":false,"slow too":false,"fine":true}""", answer)
            assertTrue(took < 1.seconds)
        }
    }
}
