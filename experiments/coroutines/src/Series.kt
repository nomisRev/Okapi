package experiment

import http.*
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import java.lang.management.ManagementFactory
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

@Volatile private var response: Response? = null
@Volatile private var decoded: String? = null

// The same caller and suspending handler in both modes. Only the synchronous prelude changes.
internal fun series(mode: String) {
    if (mode == "steady" || mode == "typed") return steady(mode == "typed")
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

// Use one handler instance and one call site for all the byte cases. Warm both outcomes first.
private fun steady(typed: Boolean) {
    val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    check(threads.isCurrentThreadCpuTimeSupported && threads.isThreadCpuTimeEnabled)
    check(threads.isThreadAllocatedMemoryEnabled)
    val request = Request(Method.GET, ["hello"])
    var every = 2
    var calls = 0
    val client = HttpClient {
        calls++
        if (every == 1 || (every == 2 && calls % 2 == 0)) yield()
        Response(Status.Ok, body = Content("ok"))
    }
    val call: suspend () -> String = Endpoint(Method.GET, "hello", ok(text())).client(client)
    val key = ContextKey.named<String>("steady")
    val trace = Context.root().with(key, "caller").asContextElement()
    val count = 80_000
    for (traced in [false, true]) runBlocking(if (traced) trace else EmptyCoroutineContext) {
        val thread = Thread.currentThread()
        val label = if (traced) "otel" else "plain"
        for (interval in [2, 0, 1]) {
            every = interval
            val rounds: List<Triple<Long, Long, Long>> = buildList {
                repeat(12) { round ->
                    val before = calls
                    val cpu = threads.currentThreadCpuTime
                    val bytes = threads.currentThreadAllocatedBytes
                    val start = System.nanoTime()
                    if (typed) repeat(count) { decoded = call() }
                    else repeat(count) { response = client(request) }
                    val elapsed = System.nanoTime() - start
                    val allocated = threads.currentThreadAllocatedBytes - bytes
                    val used = threads.currentThreadCpuTime - cpu
                    check(Thread.currentThread() === thread && calls == before + count)
                    check((if (typed) decoded else response?.body?.decodeToString()) == "ok")
                    check(Context.current().get(key) == if (traced) "caller" else null)
                    if (round >= 5) add(Triple(elapsed, used, allocated))
                }
            }
            val wall = rounds.map { it.first }.sorted()[3].toDouble() / count
            val cpu = rounds.map { it.second }.sorted()[3].toDouble() / count
            val bytes = rounds.map { it.third }.sorted()[3].toDouble() / count
            println("steady $label $interval $wall $cpu $bytes")
        }
    }
    check(Context.current().get(key) == null)
}
