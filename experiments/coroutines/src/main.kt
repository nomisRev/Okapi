package experiment

import arrow.fx.coroutines.resourceScope
import http.Connection
import http.Content
import http.HttpClient
import http.HttpHandler
import http.Method
import http.Port
import http.Request
import http.Response
import http.Status
import http.netty.nettyClient
import http.netty.nettyServer
import java.lang.management.ManagementFactory
import java.util.concurrent.Executors
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.io.bytestring.encodeToByteString

// Three questions, one per mode:
//   trace <scenario> <calls>   what coroutines a call makes: run it under the coroutree agent, and read the trace
//   bench                      what a call costs, and what each coroutine primitive that a call uses costs on its own
//   startup                    how long it takes from the start of the JVM to the first response

private val request = Request(Method.GET, ["hello"])
private val bytes: HttpHandler = { Response(Status.Ok, body = Content("ok")) }
private val streamed: HttpHandler = { Response(Status.Ok, body = Content(flow { emit("ok".encodeToByteString()) })) }

/** A scenario sets up what it needs, and hands [use] one call. What is set up is closed when [use] returns. */
private val scenarios: Map<String, suspend (use: suspend (call: suspend () -> Unit) -> Unit) -> Unit> = mapOf(
    // No client and no engine: what a call is without either. Every other scenario is this plus its overhead.
    "handler" to { use -> use { sink = bytes(request) } },
    "memory" to { use -> HttpClient(bytes).let { client -> use { client(request) } } },
    "memory-stream" to { use -> HttpClient(streamed).let { client -> use { client(request) } } },
    "netty" to { use -> netty(bytes, use) },
    "netty-stream" to { use -> netty(streamed, use) },
)

private suspend fun netty(handler: HttpHandler, use: suspend (call: suspend () -> Unit) -> Unit) = resourceScope {
    val server = nettyServer(handler, host = "127.0.0.1")
    val client = nettyClient("http://127.0.0.1:${server.port}")
    use { client(request) }
}

fun main(args: Array<String>) {
    if (args.firstOrNull() != "startup") println(describeJvm())
    when (args.firstOrNull()) {
        "trace" -> trace(args[1], args[2].toInt())
        "bench" -> bench(args.drop(1).toSet())
        "compare" -> compareBuilders(reverse = args.getOrNull(1) == "reverse")
        "exchange" -> compareExchanges(paths = args.getOrNull(1) == "paths")
        "series" -> series(args[1])
        "registrations" -> registrations()
        "resources" -> resources(args.getOrNull(1))
        "guards" -> guards()
        "fanout" -> fanout()
        "allocations" -> allocations(args[1], args.getOrNull(2))
        "handlers" -> handlers(args[1])
        "fixed", "changed" -> caller(args[0] == "changed")
        "startup" -> startup()
        else -> error("trace <${scenarios.keys.joinToString("|")}> <calls> | bench [names…] | compare [reverse] | exchange [paths] | series mixed|isolated|steady|typed | handlers <case> | fixed | changed | registrations | resources [case] | guards | fanout | allocations literal|query|path [trace|file.jfr] | startup")
    }
}

private fun trace(name: String, calls: Int) = runBlocking(CoroutineName("experiment")) {
    val scenario = scenarios[name] ?: error("No scenario $name")
    scenario { call -> repeat(calls) { call() } }
}

// ---- bench ----------------------------------------------------------------------------------------------------------

private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

/** Every thread: the event loops of Netty allocate on behalf of the call too. */
private fun allocated(): Long = threads.totalThreadAllocatedBytes

/** Where a result goes, so that the JIT does not drop the work that made it. */
@Volatile private var sink: Any? = null

internal class Measured(val name: String, val nanos: Double, val bytes: Double)

internal suspend fun measure(name: String, iterations: Int, op: suspend () -> Unit): Measured {
    repeat(iterations) { op() }
    val rounds = (1..7).map {
        val b0 = allocated()
        val t0 = System.nanoTime()
        repeat(iterations) { op() }
        val t1 = System.nanoTime()
        val b1 = allocated()
        Measured(name, (t1 - t0).toDouble() / iterations, (b1 - b0).toDouble() / iterations)
    }
    return Measured(name, rounds.map { it.nanos }.sorted()[3], rounds.map { it.bytes }.sorted()[3])
}

internal fun report(title: String, results: List<Measured>) {
    println()
    println(title)
    println("%-58s %12s %12s".format("", "ns/op", "bytes/op"))
    for (r in results) println("%-58s %12.0f %12.0f".format(r.name, r.nanos, r.bytes))
}

/** What [http.HttpClient] puts in the context of a call: a fresh element, each time. */
private class Marker : AbstractCoroutineContextElement(Marker) {
    companion object Key : CoroutineContext.Key<Marker>
}

// A control only. The caller has already established the context and owns all the work.
private suspend fun raw(block: suspend () -> Unit): Unit =
    suspendCoroutineUninterceptedOrReturn { block.startCoroutineUninterceptedOrReturn(it) }

private fun contexts() = runBlocking {
    val n = 300_000
    val base = coroutineContext
    val marker = Marker()
    val peer = Connection("127.0.0.1", Port(54321))
    val one = ThreadLocal<String>().asContextElement("one")
    val two = one + ThreadLocal<String>().asContextElement("two")
    val four = marker + peer + CoroutineName("call") + one
    val wide = base + four
    val replacement = Job()
    val empty: suspend () -> Unit = {}
    report("Context composition (prebuilt operands, volatile result)", [
        measure("store base", n) { sink = base },
        measure("base + empty", n) { sink = base + EmptyCoroutineContext },
        measure("base + marker", n) { sink = base + marker },
        measure("base + four", n) { sink = base + four },
        measure("wide + replacement Job", n) { sink = wide + replacement },
        measure("wide.minusKey(Job) + replacement Job", n) { sink = wide.minusKey(Job) + replacement },
    ])
    replacement.complete()
    report("Same dispatcher, synchronous body", [
        measure("direct", n) { empty() },
        measure("raw, same continuation", n) { raw(empty) },
        measure("coroutineScope", n) { coroutineScope {} },
        measure("withContext(empty)", n) { withContext(EmptyCoroutineContext) {} },
        measure("withContext(marker)", n) { withContext(marker) {} },
        measure("withContext(marker + peer)", n) { withContext(marker + peer) {} },
        measure("withContext(marker) { withContext(peer) }", n) { withContext(marker) { withContext(peer) {} } },
    ])
    // Same parent and dispatcher throughout each pair. The outer switch is outside the measurement.
    val additions: List<CoroutineContext> = [EmptyCoroutineContext, one, two]
    for (extra in additions) withContext(extra) {
        val count = extra.fold(0) { n, _ -> n + 1 }
        report("$count inherited ThreadLocal elements", [
            measure("withContext(marker)", n) { withContext(marker) {} },
            measure("launch(UNDISPATCHED)", n) { launch(start = CoroutineStart.UNDISPATCHED) {} },
        ])
    }
}

private fun bench(only: Set<String>) {
    fun wanted(group: String) = only.isEmpty() || group in only
    if (wanted("context")) contexts()
    if (wanted("calls")) report("End to end, one call", runBlocking {
        scenarios.map { [name, scenario] ->
            var result: Measured? = null
            val iterations = if (name.startsWith("netty")) 20_000 else 200_000
            scenario { call -> result = measure(name, iterations, call) }
            result!!
        }
    })

    if (wanted("primitives")) report("Primitives, one at a time, on the thread of runBlocking (subtract the baseline)", runBlocking {
        val n = 1_000_000
        [
            measure("baseline: an empty suspend lambda", n) {},
            measure("withContext(fresh element) {}           HttpClient.exchange", n) { withContext(Marker()) {} },
            measure("withContext(NonCancellable) {}          Exchange.end", n) { withContext(NonCancellable) {} },
            measure("coroutineScope {}                       Exchange.own, per stream", n) { coroutineScope {} },
            measure("coroutineScope { launch(UNDISPATCHED) } ClientConnection.exchange", n) {
                coroutineScope { launch(start = CoroutineStart.UNDISPATCHED) {} }
            },
            measure("currentCoroutineContext()[Connection]   connection()", n) { sink = currentCoroutineContext()[Connection] },
        ]
    })

    if (wanted("server")) report("What the server does per connection and per exchange", runBlocking {
        val n = 1_000_000
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val exchanges = SupervisorJob()
        val peer = Connection("127.0.0.1", Port(54321))
        // ServerConnection.handlerAdded, with and without the peer in the context.
        val withPeer = CoroutineScope(exchanges + dispatcher + peer + EmptyCoroutineContext)
        val withoutPeer = CoroutineScope(exchanges + dispatcher + EmptyCoroutineContext)
        val results = [
            measure("per connection: CoroutineScope(job + dispatcher + peer)", n) {
                CoroutineScope(exchanges + executor.asCoroutineDispatcher() + Connection("127.0.0.1", Port(54321)) + EmptyCoroutineContext)
            },
            measure("per connection: CoroutineScope(job + dispatcher)", n) {
                CoroutineScope(exchanges + executor.asCoroutineDispatcher() + EmptyCoroutineContext)
            },
            // ServerConnection.dispatch: an inline handler starts undispatched.
            measure("per exchange: launch(UNDISPATCHED) {}, peer in context", n) {
                withPeer.launch(start = CoroutineStart.UNDISPATCHED) {}
            },
            measure("per exchange: launch(UNDISPATCHED) {}, no peer", n) {
                withoutPeer.launch(start = CoroutineStart.UNDISPATCHED) {}
            },
            measure("per exchange: launch(UNDISPATCHED) { connection() }", n) {
                withPeer.launch(start = CoroutineStart.UNDISPATCHED) { sink = currentCoroutineContext()[Connection] }
            },
            measure("per exchange: launch(UNDISPATCHED) { request field }", n) {
                withoutPeer.launch(start = CoroutineStart.UNDISPATCHED) { sink = peer }
            },
        ]
        exchanges.cancel()
        executor.shutdown()
        results
    })
}

// ---- startup --------------------------------------------------------------------------------------------------------

private fun startup() {
    val t0 = System.nanoTime()
    val marks = ArrayList<Pair<String, Long>>()
    fun mark(what: String) {
        marks += what to System.nanoTime()
    }
    mark("main")
    runBlocking {
        resourceScope {
            val server = nettyServer(bytes, host = "127.0.0.1")
            mark("server listening")
            val client = nettyClient("http://127.0.0.1:${server.port}")
            mark("client made")
            client(request)
            mark("first response")
            client(request)
            mark("second response")
            repeat(1000) { client(request) }
            mark("1000 more")
        }
        mark("closed")
    }
    val uptime = ManagementFactory.getRuntimeMXBean()
    // The JVM's own start: from its start time to `main`.
    val beforeMain = uptime.uptime - (System.nanoTime() - t0) / 1_000_000
    println("startup   JVM start → main: ${beforeMain} ms (JVM, not this library)")
    var previous = t0
    for ([what, at] in marks) {
        println("startup   %-18s +%7.1f ms   (%7.1f ms after main)".format(what, (at - previous) / 1e6, (at - t0) / 1e6))
        previous = at
    }
    println("startup   classes loaded: ${ManagementFactory.getClassLoadingMXBean().totalLoadedClassCount}")
}

internal fun describeJvm(): String {
    var assertions = false
    assert(true.also { assertions = true })
    return "assertions=$assertions kotlinx.coroutines.debug=${System.getProperty("kotlinx.coroutines.debug")} java=${System.getProperty("java.version")} args=${ManagementFactory.getRuntimeMXBean().inputArguments}"
}
