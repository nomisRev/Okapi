package http.netty

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Audit fixture: postpone the first handler dispatch without blocking Netty's event loop. */
internal class DelayedStart : CoroutineDispatcher() {
    private val first = AtomicBoolean(true)
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (first.compareAndSet(true, false)) timer.schedule({ Dispatchers.Default.dispatch(context, block) }, 750, TimeUnit.MILLISECONDS)
        else Dispatchers.Default.dispatch(context, block)
    }
    private companion object {
        val timer = Executors.newSingleThreadScheduledExecutor { Thread(it, "audit-delay").apply { isDaemon = true } }
    }
}
