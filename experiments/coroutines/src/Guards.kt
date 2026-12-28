package experiment

import http.*
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import java.lang.management.ManagementFactory
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.io.bytestring.encodeToByteString

@Volatile private var observedBytes = 0

internal fun guards() {
    val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    check(threads.isThreadAllocatedMemoryEnabled && threads.isThreadCpuTimeEnabled)
    val thread = Thread.currentThread()
    val key = ContextKey.named<String>("guard")
    val trace = Context.root().with(key, "call").asContextElement()
    val req = Request(Method.GET, ["stream"])
    val chunk = "ok".encodeToByteString()
    var chunks = 1
    var pause = false
    val client = HttpClient {
        Response(Status.Ok, body = Content(flow {
            repeat(chunks) {
                if (pause) yield()
                emit(chunk)
            }
        }))
    }
    for (mode in ["one", "upstream", "downstream", "many", "otel", "unread"]) {
        val traced = mode == "otel"
        val downstream = mode == "downstream"
        val unread = mode == "unread"
        chunks = if (mode == "many") 32 else 1
        pause = mode == "upstream" || traced
        val count = if (chunks == 1) 20_000 else 5_000
        runBlocking(if (traced) trace else EmptyCoroutineContext) {
            val rounds: List<Triple<Double, Double, Double>> = buildList {
                repeat(22) { round ->
                    val cpu = threads.currentThreadCpuTime
                    val bytes = threads.currentThreadAllocatedBytes
                    val start = System.nanoTime()
                    repeat(count) {
                        observedBytes = client.exchange(req) { response ->
                            var size = 0
                            if (!unread) response.body.chunks().collect {
                                if (downstream) yield()
                                size += it.size
                            }
                            size
                        }
                    }
                    val elapsed = System.nanoTime() - start
                    val allocated = threads.currentThreadAllocatedBytes - bytes
                    val used = threads.currentThreadCpuTime - cpu
                    check(observedBytes == if (unread) 0 else chunks * chunk.size)
                    check(Thread.currentThread() === thread)
                    check(Context.current().get(key) == if (traced) "call" else null)
                    if (round >= 15) add(Triple(elapsed.toDouble() / count, used.toDouble() / count, allocated.toDouble() / count))
                }
            }
            val wall = rounds.map { it.first }.sorted()[3]
            val cpu = rounds.map { it.second }.sorted()[3]
            val bytes = rounds.map { it.third }.sorted()[3]
            println("guard $mode $wall $cpu $bytes")
        }
        check(Context.current().get(key) == null)
    }
}
