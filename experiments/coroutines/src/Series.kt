package experiment

import http.*
import java.lang.management.ManagementFactory
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

@Volatile private var response: Response? = null

// The same caller and suspending handler in both modes. Only the synchronous prelude changes.
internal fun series(mode: String) {
    require(mode == "mixed" || mode == "isolated")
    val request = Request(Method.GET, ["hello"])
    val direct = HttpClient { Response(Status.Ok, body = Content("ok")) }
    val suspended = HttpClient { yield(); Response(Status.Ok, body = Content("ok")) }
    val clock = ManagementFactory.getRuntimeMXBean()
    runBlocking {
        if (mode == "mixed") measure("sync", 100_000) { response = direct(request) }
        repeat(8) { index ->
            val start = clock.uptime
            val result = measure("yield", 50_000) { response = suspended(request) }
            println("batch ${index + 1} $start ${clock.uptime} ${result.nanos} ${result.bytes}")
        }
        check(response?.body?.decodeToString() == "ok")
    }
}
