package experiment

import http.*
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import java.lang.management.ManagementFactory
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

@Volatile private var answer: Response? = null

// Four lambda classes with identical work. Switch at the engine or at the outermost middleware.
private fun variants(next: HttpHandler): List<HttpHandler> = [
    { next(it) }, { next(it) }, { next(it) }, { next(it) },
]

private val userAgent: Middleware = { next ->
    { request -> next(request.copy(headers = request.headers + ("User-Agent" to "test/1"))) }
}

private val retryGet: Middleware = { next ->
    { request ->
        val response = next(request)
        if (response.status == Status.ServiceUnavailable && request.method == Method.GET && request.body === Content.Empty) {
            response.body.discard()
            next(request)
        } else response
    }
}

private class Traffic {
    var calls = 0
    var attempts = 0
    var successes = 0
    var pauses = 0
    var interval = 0
    var retry = false
    var last: Request? = null

    val engine: HttpHandler = { request ->
        last = request
        attempts++
        if (interval > 0 && attempts % interval == 0) {
            pauses++
            yield()
        }
        // Every 64th logical request gets one 503 followed by a successful retry.
        if (retry && attempts % 65 == 64) Response(Status.ServiceUnavailable)
        else Response(Status.Ok, body = Content("ok"))
    }

    val counted: Middleware = { next ->
        { request ->
            calls++
            next(request).also { if (it.status == Status.Ok) successes++ }
        }
    }
}

internal fun handlers(case: String) {
    val clock = ManagementFactory.getRuntimeMXBean()
    val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    check(threads.isThreadAllocatedMemoryEnabled && threads.isThreadCpuTimeEnabled)
    val request = Request(Method.GET, ["hello"])
    val traffic = Traffic()
    val key = ContextKey.named<String>("traffic")
    val traced = case.startsWith("otel")
    val chain = case.startsWith("chain") || traced
    val cycle = chain || case.startsWith("wire")
    require(cycle || case in ["same", "client", "class", "yield", "both", "warm"])
    val width = if (cycle) case.last().digitToInt() else 1
    require(width in [1, 2, 4])
    val engines = variants(traffic.engine)
    check(engines.map { it.javaClass }.distinct().size == 4)
    val clients: Array<HttpClient> = Array(4) { i ->
        val index = if (cycle) i % width else if (case in ["class", "both", "warm"]) i else 0
        if (chain) HttpClient(engines[0]).with(
            { next -> variants(next)[index] }, traffic.counted, userAgent, retryGet,
        ) else HttpClient(engines[index])
    }
    val trace = if (traced) Context.root().with(key, "call").asContextElement() else EmptyCoroutineContext
    val thread = Thread.currentThread()
    val count = 50_000
    val rows: Array<LongArray> = Array(40) { LongArray(5) }
    runBlocking(trace) {
        // Use the very same loop and call site on either side of the change.
        for (round in -16..23) {
            val after = round >= 0
            traffic.interval = when {
                cycle -> 2
                case == "warm" -> 1
                after && case in ["yield", "both"] -> 1
                else -> 0
            }
            traffic.retry = chain
            val offset = if (!cycle && after && case != "same") 1 else 0
            val mask = if (cycle) 3 else 0
            val uptime = clock.uptime
            val cpu = threads.currentThreadCpuTime
            val bytes = threads.currentThreadAllocatedBytes
            val start = System.nanoTime()
            repeat(count) { i -> answer = clients[((i xor (i shr 2)) and mask) + offset](request) }
            val wall = System.nanoTime() - start
            val allocated = threads.currentThreadAllocatedBytes - bytes
            val used = threads.currentThreadCpuTime - cpu
            val end = clock.uptime
            val total = (round + 17) * count
            val extra = if (chain) total / 64 else 0
            check(traffic.attempts == total + extra)
            check(traffic.pauses == when {
                cycle -> traffic.attempts / 2
                traffic.interval == 1 -> if (case == "warm") total else (round + 1) * count
                else -> 0
            })
            if (chain) {
                check(traffic.calls == total && traffic.successes == total)
                check(traffic.last?.headers?.all("User-Agent") == ["test/1"])
            }
            check(Thread.currentThread() === thread && answer?.body?.decodeToString() == "ok")
            check(Context.current().get(key) == if (traced) "call" else null)
            val row = rows[round + 16]
            row[0] = uptime
            row[1] = end
            row[2] = wall
            row[3] = used
            row[4] = allocated
        }
    }
    check(Context.current().get(key) == null)
    rows.forEachIndexed { index, row ->
        val costs = row.drop(2).joinToString(" ") { (it.toDouble() / count).toString() }
        println("round ${index - 16} ${row[0]} ${row[1]} $costs")
    }
}
