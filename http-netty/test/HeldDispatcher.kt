package http.netty

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Test-owned dispatch queue. Netty's threads remain free while the caller is held. */
internal class HeldDispatcher(private var held: Boolean = false) : CoroutineDispatcher() {
    private val pending = ArrayList<Pair<CoroutineContext, Runnable>>()
    fun hold() = synchronized(pending) { held = true }
    fun release() {
        val ready = synchronized(pending) { held = false; pending.toList().also { pending.clear() } }
        for ([context, block] in ready) Dispatchers.Default.dispatch(context, block)
    }
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        val queued = synchronized(pending) {
            if (held) { pending.add(context to block); true } else false
        }
        if (!queued) Dispatchers.Default.dispatch(context, block)
    }
}
