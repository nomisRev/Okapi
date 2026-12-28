package experiment

import http.*
import java.lang.management.ManagementFactory
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

@Volatile private var received: Response? = null

// The original measure() sees two different operation classes. Keep the engine switch in both runs.
private fun operation(client: HttpClient, request: Request, second: Boolean): suspend () -> Unit =
    if (second) { -> received = client(request) } else { -> received = client(request) }

internal fun caller(change: Boolean) {
    val clock = ManagementFactory.getRuntimeMXBean()
    val request = Request(Method.GET, ["hello"])
    val direct = HttpClient { Response(Status.Ok, body = Content("ok")) }
    val suspended = HttpClient { yield(); Response(Status.Ok, body = Content("ok")) }
    val first = operation(direct, request, false)
    val next = operation(suspended, request, change)
    check((first.javaClass != next.javaClass) == change)
    runBlocking {
        measure("memory", 100_000, first)
        val rows: List<String> = buildList {
            repeat(5) { i ->
                val start = clock.uptime
                val result = measure("memory-yield", 50_000, next)
                add("batch $i $start ${clock.uptime} ${result.nanos} ${result.bytes}")
            }
        }
        check(received?.body?.decodeToString() == "ok")
        rows.forEach(::println)
    }
}
