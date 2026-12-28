package experiment

import http.*
import java.lang.management.ManagementFactory
import java.nio.file.Path as FilePath
import jdk.jfr.Recording
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.encodeToByteString

@Volatile private var observed: Response? = null

// Each fork runs the same sequence of handlers. Profiling forks only run one case.
internal fun resources(profile: String?) = runBlocking {
    val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    check(threads.isThreadAllocatedMemoryEnabled && threads.isThreadCpuTimeEnabled)
    val thread = Thread.currentThread()
    val req = Request(Method.GET, ["hello"])
    val done = CompletableDeferred(Unit)
    val chunk = "ok".encodeToByteString()
    val twice: Middleware = { next -> { request -> next(request); next(request) } }
    for (mode in ["bytes", "upload", "stream", "yield", "both", "retry", "discard", "pending"]) {
        if (profile != null && mode != profile) continue
        val upload = mode in ["upload", "both", "retry"]
        val stream = mode in ["stream", "yield", "both", "retry", "discard"]
        val pause = mode == "yield"
        val pending = mode == "pending"
        val discard = mode == "discard"
        val engine = HttpClient {
            if (upload) callWaitsFor(done)
            if (pending) {
                val rest = CompletableDeferred<Unit>()
                callWaitsFor(rest)
                launch { rest.complete(Unit) }
            }
            Response(Status.Ok, body = if (stream) Content(flow {
                if (pause) yield()
                emit(chunk)
            }) else Content(chunk))
        }
        val client = if (mode == "retry") engine.with(twice) else engine
        val recording = if (profile == null) null else Recording().apply {
            enable("jdk.ObjectAllocationOutsideTLAB").withStackTrace()
        }
        val rounds: List<Triple<Double, Double, Double>> = buildList {
            repeat(if (recording == null) 27 else 11) { round ->
                val capture = recording != null && round == 10
                val count = if (capture) 512 else if (mode == "retry" || discard) 12_000 else 25_000
                if (capture) recording?.start()
                val cpu = threads.currentThreadCpuTime
                val before = threads.currentThreadAllocatedBytes
                val start = System.nanoTime()
                if (discard) repeat(count) { observed = client.exchange(req) { it } }
                else repeat(count) { observed = client(req) }
                val wall = System.nanoTime() - start
                val bytes = threads.currentThreadAllocatedBytes - before
                val used = threads.currentThreadCpuTime - cpu
                if (capture) recording?.stop()
                check(Thread.currentThread() === thread && observed?.status == Status.Ok)
                if (!discard) check(observed?.body?.decodeToString() == "ok")
                if (capture || round >= 20) add(Triple(wall.toDouble() / count, used.toDouble() / count, bytes.toDouble() / count))
            }
        }
        val mid = rounds.size / 2
        val wall = rounds.map { it.first }.sorted()[mid]
        val cpu = rounds.map { it.second }.sorted()[mid]
        val bytes = rounds.map { it.third }.sorted()[mid]
        println("resources $mode $wall $cpu $bytes")
        recording?.use { it.dump(FilePath.of("$mode.jfr")) }
    }
}
