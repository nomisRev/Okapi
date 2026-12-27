package experiment

import http.*
import io.opentelemetry.context.Context
import io.opentelemetry.context.ContextKey
import io.opentelemetry.extension.kotlin.asContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.*

// Each dispatch goes through a queue, including yield on the same thread.
internal class Loop : CoroutineDispatcher() {
    private val pending = ArrayDeque<Runnable>()
    override fun dispatch(context: CoroutineContext, block: Runnable) { pending.addLast(block) }
    val size get() = pending.size
    fun step() = pending.removeFirst().run()
}

@Volatile private var observed: Any? = null

private suspend fun readMarker(pause: Boolean): CallMarker? {
    if (pause) yield()
    return currentCoroutineContext()[CallMarker]
}

private class Case(val name: String, val run: suspend () -> Unit)

// Each isolated build changes only the boundary in HttpClient.exchange. The wire is in memory.
internal fun compareExchanges() {
    val trace = Context.root().with(ContextKey.named<String>("exchange"), "caller").asContextElement()
    val request = Request(Method.GET, ["hello"])
    val contexts: List<CoroutineContext> = [EmptyCoroutineContext, trace]
    for (extra in contexts) runBlocking(extra) {
        val direct = HttpClient { Response(Status.Ok, body = Content("ok")) }
        val suspended = HttpClient { yield(); Response(Status.Ok, body = Content("ok")) }
        report(if (extra === trace) "OTel" else "plain", [
            measure("memory", 100_000) { observed = direct(request) },
            measure("memory-yield", 50_000) { observed = suspended(request) },
        ])
    }
}

private suspend fun compare(title: String, pause: Boolean, reverse: Boolean, cases: List<Case>) {
    val runs = if (reverse) cases.reversed() else cases
    report(title, runs.map { measure(it.name, if (pause) 40_000 else 150_000, it.run) })
}

internal fun compareBuilders(reverse: Boolean) {
    val trace = Context.root().with(ContextKey.named<String>("exchange"), "server").asContextElement()
    val contexts: List<CoroutineContext> = [EmptyCoroutineContext, trace]
    for (extra in contexts) for (pause in [false, true]) {
        val label = (if (extra === trace) "OTel" else "plain") + (if (pause) " yield" else " sync")
        val loop = Loop()
        val parent = SupervisorJob()
        val server = CoroutineScope(parent + loop + Connection("127.0.0.1", Port(54321)) + extra)
        val prepared = PreparedLaunch(server)
        val answer: suspend CoroutineScope.() -> Unit = {
            if (pause) yield()
            observed = currentCoroutineContext()[Job]
        }
        fun finish(job: Job) {
            if (pause) loop.step()
            check(job.isCompleted && !job.isCancelled && loop.size == 0)
        }
        try {
            // The caller already has the trace for the lexical operations.
            runBlocking(extra) {
                compare("Client $label", pause, reverse, [
                    Case("withContext") { observed = withContext(CallMarker()) { readMarker(pause) } },
                    Case("contextOnly") { observed = contextOnly(CallMarker()) { readMarker(pause) } },
                    Case("framed") { observed = framed(CallMarker()) { readMarker(pause) } },
                    Case("scopedFrame") { observed = scopedFrame(CallMarker()) { readMarker(pause) } },
                    Case("guardedFrame") { observed = guardedFrame(CallMarker()) { readMarker(pause) } },
                ])
            }
            // Enter as a callback without ambient state. ownedLaunch misses the trace on entry.
            runBlocking {
                compare("Server $label (reusable=${prepared.reusable})", pause, reverse, [
                    Case("launch(UNDISPATCHED)") { finish(server.launch(start = CoroutineStart.UNDISPATCHED, block = answer)) },
                    Case("ownedLaunch") { finish(server.ownedLaunch(answer)) },
                    Case("prepared (reused)") { finish(prepared.start(answer)) },
                    Case("prepared (one use)") { finish(PreparedLaunch(server).start(answer)) },
                ])
            }
        } finally {
            parent.cancel()
        }
    }
}
