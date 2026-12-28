package experiment

import http.*
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import java.lang.management.ManagementFactory
import java.nio.file.Path as FilePath
import jdk.jfr.Recording
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield

@Volatile private var result: String? = null

// Store the request so the JIT has to materialize it even with a trivial in-memory engine.
private class Engine {
    var count = 0
    var pause = false
    lateinit var last: Request
    val client = HttpClient { request ->
        count++
        last = request
        if (pause) yield()
        Response(Status.Ok, body = Content("ok"))
    }
}

internal fun allocations(kind: String, diagnostic: String?) {
    val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    check(threads.isThreadAllocatedMemoryEnabled && threads.isThreadCpuTimeEnabled)
    val engine = Engine()
    val fixed: suspend () -> String = Endpoint(Method.GET, "hello", ok(text())).client(engine.client)
    val query = kind == "query"
    val dynamic: suspend (Int) -> String = if (query)
        Endpoint(Method.GET, "hello", ok(text())) { Query.int("page") }.client(engine.client)
    else Endpoint(Method.GET, "hello" / Path.int("id"), ok(text())).client(engine.client)
    require(kind in ["literal", "query", "path"])
    val key = ContextKey.named<String>("typed")
    val trace = Context.root().with(key, "call").asContextElement()
    val thread = Thread.currentThread()
    val tiny = diagnostic == "trace"
    val recording = if (diagnostic == null || tiny) null else Recording().apply {
        enable("jdk.ObjectAllocationOutsideTLAB").withStackTrace()
    }
    for (mode in ["plain", "yield", "otel"]) runBlocking(if (mode == "otel") trace else EmptyCoroutineContext) {
        engine.pause = mode != "plain"
        val rounds: List<Triple<Double, Double, Double>> = buildList {
            repeat(if (tiny) 1 else 14) { round ->
                val profile = recording != null && mode == "plain" && round == 13
                val count = if (tiny) 2 else if (profile) 512 else 50_000
                val before = engine.count
                if (profile) recording.start()
                val cpu = threads.currentThreadCpuTime
                val bytes = threads.currentThreadAllocatedBytes
                val start = System.nanoTime()
                if (kind == "literal") repeat(count) { result = fixed() }
                else repeat(count) { result = dynamic(it) }
                val wall = System.nanoTime() - start
                val allocated = threads.currentThreadAllocatedBytes - bytes
                val used = threads.currentThreadCpuTime - cpu
                if (profile) recording.stop()
                val request = engine.last
                check(engine.count == before + count && result == "ok")
                check(request.headers["Accept"] == "text/plain")
                check(request.path == if (kind == "path") ["hello", (count - 1).toString()] else ["hello"])
                check(request.query["page"] == if (query) (count - 1).toString() else null)
                check(Thread.currentThread() === thread)
                check(Context.current().get(key) == if (mode == "otel") "call" else null)
                if (round >= 7 || tiny) add(Triple(wall.toDouble() / count, used.toDouble() / count, allocated.toDouble() / count))
                if (profile) println("recorded $count ${allocated.toDouble() / count}")
            }
        }
        val mid = rounds.size / 2
        val wall = rounds.map { it.first }.sorted()[mid]
        val cpu = rounds.map { it.second }.sorted()[mid]
        val bytes = rounds.map { it.third }.sorted()[mid]
        println("cost $kind $mode $wall $cpu $bytes")
    }
    check(Context.current().get(key) == null)
    recording?.use { it.dump(FilePath.of(checkNotNull(diagnostic))) }
}
