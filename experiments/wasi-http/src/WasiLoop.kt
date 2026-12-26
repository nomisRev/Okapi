package impl

import bindings.MonotonicClock
import bindings.Poll
import kotlin.coroutines.Continuation
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlinx.coroutines.*

/** One synchronous incoming-handler call owns its continuations and WASI resources. */
@OptIn(InternalCoroutinesApi::class)
internal class WasiLoop : CoroutineDispatcher(), Delay {
    private val ready = ArrayDeque<Runnable>()
    private val waiting = mutableListOf<Wait>()

    private inner class Wait(val resource: Poll.Pollable, val action: Runnable) : DisposableHandle {
        override fun dispose() {
            if (waiting.remove(this)) resource.close()
        }

        fun fire() {
            if (waiting.remove(this)) {
                resource.close()
                action.run()
            }
        }
    }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        ready.addLast(block)
    }

    private fun timer(millis: Long): Poll.Pollable =
        MonotonicClock.subscribeDuration(millis.coerceIn(0, Long.MAX_VALUE / 1_000_000).toULong() * 1_000_000uL)

    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle =
        Wait(timer(timeMillis), block).also { waiting.add(it) }

    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) =
        listen(timer(timeMillis), continuation)

    fun listen(resource: Poll.Pollable, continuation: CancellableContinuation<Unit>) {
        val wait = Wait(resource, Runnable { continuation.resume(Unit) })
        waiting.add(wait)
        continuation.invokeOnCancellation { wait.dispose() }
    }

    fun run(block: suspend CoroutineScope.() -> Unit) {
        val job = Job()
        var result: Result<Unit>? = null
        val call: suspend () -> Unit = { coroutineScope(block) }
        try {
            call.startCoroutine(Continuation(this + job) { result = it })
            while (result == null) {
                if (ready.isNotEmpty()) {
                    ready.removeFirst().run()
                    // A coroutine yielding repeatedly must not starve a timer.
                    if (ready.isNotEmpty()) waiting.filter { it.resource.ready() }.forEach { it.fire() }
                } else {
                    check(waiting.isNotEmpty()) { "Suspended without a WASI resource or timer" }
                    // wasi:io/poll@0.2.9. Indices refer to the snapshot before any callbacks run.
                    val snapshot = waiting.toList()
                    for (index in Poll.poll(snapshot.map { it.resource })) snapshot[index.toInt()].fire()
                }
            }
            result.getOrThrow()
        } finally {
            job.cancel()
            while (ready.isNotEmpty()) ready.removeFirst().run()
            waiting.toList().forEach { it.dispose() }
        }
    }
}

internal suspend fun Poll.Pollable.awaitReady() {
    val loop = coroutineContext[ContinuationInterceptor] as WasiLoop
    suspendCancellableCoroutine<Unit> { loop.listen(this, it) }
}
