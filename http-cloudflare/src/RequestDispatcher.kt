@file:OptIn(ExperimentalWasmJsInterop::class)

package http.cloudflare

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

// See issue 22. When A unlocks a mutex, the waiter B must resume in B's I/O context.
// Register the promise continuation in B *before* A can wake it. Scheduling a microtask
// in dispatch would register it in A. This is behaviour observed in workerd.
private fun gate(resume: () -> Unit): JsAny =
    js("(() => { let open; new Promise(resolve => { open = resolve; }).then(() => resume()); return open; })()")

private fun open(gate: JsAny): Unit = js("void gate()")

internal class RequestDispatcher : CoroutineDispatcher() {
    private val pending = ArrayDeque<Runnable>()
    private var next = gate(::drain)
    private var scheduled = false

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        pending.addLast(block)
        if (!scheduled) {
            scheduled = true
            open(next)
        }
    }

    private fun drain() {
        scheduled = false
        next = gate(::drain)
        repeat(pending.size) { pending.removeFirst().run() }
    }
}
