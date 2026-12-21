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
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.js.Promise
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.currentCoroutineContext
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

/** Takes the lock and is then dropped by the runtime: it stops its own timer and waits for what never comes. */
val dropped = Endpoint(GET, "probe-dropped", ok(text()))

/** Answers while work of the request still holds the lock over a call: the runtime drops that work with the request. */
val droppedFetch = Endpoint(GET, "probe-dropped-fetch", ok(text()))

/** Millions of steps with no suspension: nothing else in the isolate runs meanwhile, and every timer is late after it. */
val burn = Endpoint(GET, "probe-burn" / Path.int("millions"), ok(text()))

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
    dropped.server { logged("dropped") { tag -> println("$tag asks"); lock.withLock { println("$tag has the lock"); currentCoroutineContext()[Alive]?.rest(); CompletableDeferred<Unit>().await() }; "never" } },
    droppedFetch.server {
        val work = currentCoroutineContext()[Alive]?.scope
        work?.launch { logged("dropped-fetch") { tag -> println("$tag asks"); lock.withLock { println("$tag has the lock"); slow.client(other)(3000) } } }
        yield()
        if (work == null) "no work: this probe needs keep=2 or 3" else "answered, and its work holds the lock over a call"
    },
    burn.server { millions -> var x = 1L; repeat(millions) { repeat(1_000_000) { x = x * 6364136223846793005L + 1442695040888963407L } }; "burned $millions million steps, ${x and 0xff}" },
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

    /** The runtime dropped the request: no turn of its own comes any more, so its steps run in the turn that asks. */
    var dropped = false

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queue.addLast(block)
        if (!draining) again()
    }

    private fun again() = if (dropped) queueMicrotask(::drain) else wake(resolver)

    private fun drain() {
        draining = true
        try {
            while (true) (queue.removeFirstOrNull() ?: break).run()
        } finally {
            draining = false
            if (!dropped) resolver = arm(::drain)
            if (queue.isNotEmpty()) again()
        }
    }
}

// A request that the runtime dropped is neither resumed nor cancelled. Here the requests that are still there unwind it.

private fun every(ms: Int, beat: () -> Unit): JsAny = js("setInterval(beat, ms)")

private fun end(interval: JsAny): Unit = js("clearInterval(interval)")

private val requests = ArrayList<Alive>()

/**
 * A request that runs, as the others see it. Its own timer counts [beats] every 100 ms, and that timer is also what
 * keeps the runtime from calling it hung. A dropped request has no timers any more. So a request whose count did not
 * move over three beats of another is taken for dropped, and that other cancels it: its `finally` blocks then run in
 * the turn of the one that noticed. With [unwinds] off it only beats.
 */
class Alive(private val whole: Job, private val dispatcher: OfRequest, private val unwinds: Boolean) : AbstractCoroutineContextElement(Alive) {
    companion object Key : CoroutineContext.Key<Alive>

    /** For work of the request that its exchange does not wait for. */
    val scope: CoroutineScope get() = CoroutineScope(whole + dispatcher + this)

    private var beats = 0
    private var timer: JsAny? = null
    private val seen = HashMap<Alive, Int>()
    private val missed = HashMap<Alive, Int>()

    fun start() {
        requests += this
        timer = every(100) { beats++; if (unwinds) lookAround() }
        whole.invokeOnCompletion { rest(); requests -= this }
    }

    /** Stops the timer. A probe does this to be dropped as the runtime would drop a request. */
    fun rest() { timer?.let(::end); timer = null }

    private fun lookAround() {
        for (other in requests.toList()) {
            if (other === this) continue
            if (seen[other] != other.beats) { seen[other] = other.beats; missed[other] = 0; continue }
            val times = (missed[other] ?: 0) + 1
            missed[other] = times
            if (times >= 3) other.unwind()
        }
    }

    private fun unwind() {
        println("unwinding a request that the runtime dropped")
        requests -= this
        dispatcher.dropped = true
        whole.cancel(CancellationException("The runtime dropped this request"))
    }
}

/**
 * One request on a dispatcher of its own. [keep] is what keeps the runtime from calling it hung for as long as its
 * exchange runs, which is until the body of the response is sent: 0 nothing, 1 a timer that never fires, 2 the beat of
 * [Alive], with which requests unwind the ones that were dropped, 3 that beat and no unwinding.
 */
internal fun ofRequest(handler: HttpHandler, request: JsAny, keep: Int): Promise<JsAny?> {
    val whole = Job()
    val dispatcher = OfRequest()
    // Before the exchange: it starts in this very call, and runs until it first suspends.
    val alive = if (keep >= 2) Alive(whole, dispatcher, unwinds = keep == 2).also { it.start() } else null
    val response = fetchHandler(CoroutineScope(dispatcher + whole + (alive ?: EmptyCoroutineContext)), handler)(request)
    // `fetchHandler` has started the exchange by now, under a supervisor that is a child of `whole`.
    whole.children.forEach { (it as? CompletableJob)?.complete() }
    whole.complete()
    if (keep == 1) stayAlive().let { timer -> whole.invokeOnCompletion { clear(timer) } }
    return response
}

@JsExport
fun serveProbeOfRequest(request: JsAny, keep: Int): Promise<JsAny?> = ofRequest(probes, request, keep)
