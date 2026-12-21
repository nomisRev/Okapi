@file:OptIn(ExperimentalWasmJsInterop::class, DelicateCoroutinesApi::class)

import http.Endpoint
import http.HttpHandler
import http.Method.GET
import http.Path
import http.client
import http.div
import http.json
import http.lines
import http.fetch.fetchClient
import http.fetch.fetchHandler
import http.ok
import http.routes
import http.server
import http.text
import kotlin.coroutines.CoroutineContext
import kotlin.js.Promise
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

// Probes of issue 9, questions 6 and 7: what the runtime does to coroutines of several requests that share
// one dispatcher and one lock. `worker.mjs` sends every path that starts with `/probe-` here.

val dispatcher = Endpoint(GET, "probe-dispatcher", ok(text()))

/** More than 16 steps in one turn make the dispatcher go on in a timer, and not in the turn that asked. */
val yields = Endpoint(GET, "probe-yields" / Path.int("n"), ok(text()))

/** Work left running with no `waitUntil`, which takes [yields] steps. */
val floating = Endpoint(GET, "probe-floating" / Path.int("n"), ok(text()))

/** A lock that every request shares, held over a timer, and over a call to another service. */
val locked = Endpoint(GET, "probe-locked" / Path.int("ms"), ok(text()))
val lockedFetch = Endpoint(GET, "probe-locked-fetch" / Path.int("ms"), ok(text()))

/** The lock taken in the middle of a streamed response, so after the response itself is there. */
val lockedStream = Endpoint(GET, "probe-locked-stream" / Path.int("ms"), ok(json.lines<String>()))

/** The lock held while the body is written, 50 ms apart: a client that leaves is noticed, as its writes fail. */
val lockedTicks = Endpoint(GET, "probe-locked-ticks" / Path.int("n"), ok(json.lines<Int>()))

/** Steps on `Dispatchers.Default` from inside a request, as `withContext(Dispatchers.Default)` or a library would ask. */
val onDefault = Endpoint(GET, "probe-default" / Path.int("n"), ok(text()))

private val other = fetchClient("http://127.0.0.1:8799")
private val lock = Mutex()
private var calls = 0

/** Says in the log of `wrangler dev` what became of a request that took, or waited for, the lock. */
private suspend fun <A> logged(name: String, block: suspend (String) -> A): A {
    val tag = "$name#${++calls}"
    try {
        return block(tag)
    } catch (e: CancellationException) {
        println("$tag was cancelled: ${e.message}")
        throw e
    } finally {
        println("$tag is over")
    }
}

private val probes = routes(
    dispatcher.server { Dispatchers.Default.toString() },
    yields.server { n -> repeat(n) { yield() }; "yielded $n times" },
    floating.server { n -> GlobalScope.launch { repeat(n) { yield() }; println("floating: all $n yields ran") }; "launched" },
    locked.server { ms -> logged("locked") { tag -> println("$tag asks"); lock.withLock { println("$tag has the lock"); delay(ms.toLong()) }; "had the lock" } },
    lockedStream.server { ms -> flow { emit("first"); logged("locked-stream") { tag -> println("$tag asks"); lock.withLock { println("$tag has the lock"); delay(ms.toLong()) } }; emit("had the lock") } },
    lockedTicks.server { n -> flow { logged("locked-ticks") { tag -> println("$tag asks"); lock.withLock { println("$tag has the lock"); repeat(n) { delay(50); emit(it) } } } } },
    onDefault.server { n -> withContext(Dispatchers.Default) { repeat(n) { yield() } }; "ran $n steps on Dispatchers.Default" },
    lockedFetch.server { ms -> logged("locked-fetch") { tag -> println("$tag asks"); lock.withLock { println("$tag has the lock"); slow.client(other)(ms) }; "had the lock" } },
)

private val handleProbe = fetchHandler(GlobalScope, probes)

@JsExport
fun serveProbe(request: JsAny): Promise<JsAny?> = handleProbe(request)

private fun queueMicrotask(step: () -> Unit): Unit = js("queueMicrotask(step)")

/**
 * A dispatcher whose queue is empty when a turn of JavaScript ends: every step runs in the turn that asked for it,
 * so no step ever waits for a timer, which in a Worker belongs to one request and goes with it.
 */
object SameTurn : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()
    private var draining = false

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue.addLast(block)
        if (!draining) { draining = true; queueMicrotask(::drain) }
    }

    private fun drain() {
        try {
            while (true) (queue.removeFirstOrNull() ?: break).run()
        } finally {
            draining = false
            if (queue.isNotEmpty()) { draining = true; queueMicrotask(::drain) }
        }
    }
}

private val handleProbeSameTurn = fetchHandler(CoroutineScope(SameTurn), probes)

@JsExport
fun serveProbeSameTurn(request: JsAny): Promise<JsAny?> = handleProbeSameTurn(request)

// The steps of one request, run in turns of that request whoever asks for them.

/** A promise made now, so in the request that is running, which runs [drain] when the function it returns is called. */
private fun arm(drain: () -> Unit): JsAny = js("(() => { let wake; new Promise(resolve => { wake = resolve; }).then(() => drain()); return wake; })()")

private fun wake(resolver: JsAny): Unit = js("resolver()")

/** A timer that never fires in practice: while a request has one, the runtime does not give it up as hung. */
private fun stayAlive(): JsAny = js("setTimeout(() => {}, 2147483647)")

private fun clear(timer: JsAny): Unit = js("clearTimeout(timer)")

/**
 * The dispatcher of one request. A step that this request asks for runs in the same turn, as with [SameTurn]. A step
 * that another request asks for, by releasing a lock that this one waits for, runs in a turn of this request and not of
 * the other: the runtime runs what follows a promise in the request that made the promise. So what the step opens is
 * this request's. Made in the request it is for.
 */
class OfRequest : CoroutineDispatcher() {
    private val queue = ArrayDeque<Runnable>()
    private var draining = false
    private var resolver: JsAny = arm(::drain)

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue.addLast(block)
        if (!draining) wake(resolver)
    }

    private fun drain() {
        draining = true
        try {
            while (true) (queue.removeFirstOrNull() ?: break).run()
        } finally {
            draining = false
            resolver = arm(::drain)
            if (queue.isNotEmpty()) wake(resolver)
        }
    }
}

/**
 * One request on a dispatcher of its own, and with [keep] a timer of its own for as long as its exchange runs, which is
 * until the body of the response is sent and not only until the response is there.
 */
internal fun ofRequest(handler: HttpHandler, request: JsAny, keep: Boolean): Promise<JsAny?> {
    val whole = Job()
    val response = fetchHandler(CoroutineScope(OfRequest() + whole), handler)(request)
    // `fetchHandler` has started the exchange by now, under a supervisor that is the one child of `whole`.
    whole.children.forEach { (it as CompletableJob).complete() }
    whole.complete()
    if (keep) stayAlive().let { timer -> whole.invokeOnCompletion { clear(timer) } }
    return response
}

@JsExport
fun serveProbeOfRequest(request: JsAny, keep: Boolean): Promise<JsAny?> = ofRequest(probes, request, keep)
