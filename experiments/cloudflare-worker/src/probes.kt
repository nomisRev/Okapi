@file:OptIn(ExperimentalWasmJsInterop::class, DelicateCoroutinesApi::class)

import http.Endpoint
import http.Method.GET
import http.Path
import http.client
import http.div
import http.fetch.fetchClient
import http.fetch.fetchHandler
import http.ok
import http.routes
import http.server
import http.text
import kotlin.js.Promise
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

private val other = fetchClient("http://127.0.0.1:8799")
private val lock = Mutex()

private val probes = routes(
    dispatcher.server { Dispatchers.Default.toString() },
    yields.server { n -> repeat(n) { yield() }; "yielded $n times" },
    floating.server { n -> GlobalScope.launch { repeat(n) { yield() }; println("floating: all $n yields ran") }; "launched" },
    locked.server { ms -> lock.withLock { delay(ms.toLong()) }; "had the lock" },
    lockedFetch.server { ms -> lock.withLock { slow.client(other)(ms) }; "had the lock" },
)

private val handleProbe = fetchHandler(GlobalScope, probes)

@JsExport
fun serveProbe(request: JsAny): Promise<JsAny?> = handleProbe(request)
