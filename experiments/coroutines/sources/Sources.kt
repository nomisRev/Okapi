package experiment

import arrow.fx.coroutines.resourceScope
import http.*
import http.java.javaClient
import http.netty.nettyClient
import http.netty.nettyServer
import http.okhttp.okHttpClient
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import java.lang.management.ManagementFactory
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.ByteString

private val request = Request(Method.GET, ["stream"])
private val chunk = ByteString(ByteArray(1024) { it.toByte() })
private val whole = ByteString(ByteArray(32768) { it.toByte() })
private val key = ContextKey.named<String>("guard")
private val trace = Context.root().with(key, "call").asContextElement()
private val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
@Volatile private var sink = 0

private class StreamTraffic {
    var bytes = 0L
    private fun wrap(transform: (Flow<ByteString>) -> Flow<ByteString>): Middleware = { next ->
        { req ->
            val response = next(req)
            val body = response.body as Content.Stream
            response.copy(body = Content(transform(body.chunks), body.length))
        }
    }

    private val counted = wrap { source -> source.onEach { bytes += it.size } }
    private val relay = wrap { source -> flow { emitAll(source) } }
    private val limited = wrap { source ->
        var remaining = whole.size
        source.map { part ->
            remaining -= part.size
            check(remaining >= 0)
            part
        }
    }

    fun client(base: HttpClient, mode: String): HttpClient = when (mode) {
        "count", "otel" -> base.with(counted)
        "relay" -> base.with(relay)
        "stack" -> base.with(counted, limited, relay)
        else -> base
    }
}

private fun memory(mode: String): HttpClient {
    var turn = 0
    return HttpClient {
        val one = mode == "one" || mode == "operator" || mode == "mixed"
        val chunks = flow {
            if (one) emit(whole) else repeat(32) { emit(chunk) }
        }
        val transform = mode == "fallback" || mode == "operator" || (mode == "mixed" && turn++ % 2 == 0)
        val source = if (transform) chunks.map { it }.catch { throw it } else chunks
        Response(Status.Ok, body = Content(source))
    }
}

private suspend fun measure(engine: String, mode: String, base: HttpClient, audit: Boolean) {
    val net = engine != "memory"
    val traffic = StreamTraffic()
    val client = traffic.client(base, mode)
    val traced = mode == "otel"
    val count = if (audit) 1 else if (net) 96 else 4000
    val warm = if (audit) 0 else if (net) 9 else 20
    val samples = if (audit) 1 else 7
    val rows = mutableListOf<DoubleArray>()
    fun allocated() = if (net) bean.totalThreadAllocatedBytes else bean.currentThreadAllocatedBytes
    if (audit) println("case $engine $mode")
    withContext(if (traced) trace else EmptyCoroutineContext) {
        repeat(warm + samples) { round ->
            val before = traffic.bytes
            val cpu = bean.currentThreadCpuTime
            val alloc = allocated()
            val start = System.nanoTime()
            var chunks = 0
            var total = 0
            repeat(count) {
                val n = client.exchange(request) { response ->
                    check(response.status == Status.Ok)
                    var size = 0
                    (response.body as Content.Stream).chunks.collect {
                        if (traced && size == 0) {
                            yield()
                            check(Context.current().get(key) == "call")
                        }
                        chunks++
                        size += it.size
                    }
                    size
                }
                check(n == whole.size)
                total += n
            }
            sink = total
            val wall = System.nanoTime() - start
            val bytes = allocated() - alloc
            val used = bean.currentThreadCpuTime - cpu
            if (mode == "count" || mode == "stack" || traced) check(traffic.bytes - before == total.toLong())
            if (round >= warm) rows.add(doubleArrayOf(wall.toDouble(), used.toDouble(), bytes.toDouble(), chunks.toDouble()))
        }
    }
    check(Context.current().get(key) == null)
    val result = (0..3).joinToString(" ") { i -> (rows.map { it[i] }.sorted()[samples / 2] / count).toString() }
    println("source $engine $mode $result")
}

internal fun sources(args: Array<String>) = runBlocking {
    check(bean.isThreadAllocatedMemoryEnabled && bean.isThreadCpuTimeEnabled)
    val audit = args[1] == "audit"
    val reverse = args.getOrNull(2) == "reverse"
    fun order(modes: List<String>) = if (reverse) modes.reversed() else modes
    if (audit || args[1] == "memory") {
        for (mode in order(["one", "operator", "many", "fallback", "count", "relay", "stack", "otel", "mixed"])) {
            measure("memory", mode, memory(mode), audit)
        }
    }
    if (audit || args[1] == "net") resourceScope {
        val server = nettyServer({ Response(Status.Ok, body = Content(flow { repeat(32) { emit(chunk) } })) }, host = "127.0.0.1")
        val url = "http://127.0.0.1:${server.port}"
        for (engine in order(["netty", "java", "okhttp"])) {
            val client = when (engine) {
                "netty" -> nettyClient(url)
                "java" -> javaClient(url)
                else -> okHttpClient(url)
            }
            for (mode in order(["plain", "count", "stack"])) measure(engine, mode, client, audit)
        }
    }
}
