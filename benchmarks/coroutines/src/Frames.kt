package experiment

import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.coroutines.jvm.internal.CoroutineStackFrame
import kotlinx.coroutines.*

// Only an ordinary marker. The caller has already installed its own thread state.
internal suspend fun <T> framed(marker: CallMarker, block: suspend () -> T): T =
    suspendCoroutineUninterceptedOrReturn { caller ->
        caller.context.ensureActive()
        block.startCoroutineUninterceptedOrReturn(object : Continuation<T>, CoroutineStackFrame {
            override val context = caller.context + marker
            override val callerFrame get() = caller as? CoroutineStackFrame
            override fun getStackTraceElement(): StackTraceElement? = null
            override fun resumeWith(result: Result<T>) = caller.resumeWith(result)
        })
    }

// Put the marker outside the scope so the scope and its children also see it.
internal suspend fun <T> scopedFrame(marker: CallMarker, block: suspend CoroutineScope.() -> T): T =
    framed(marker) { coroutineScope(block) }

// withContext re-installs inherited thread elements even when adding only a marker.
internal suspend fun <T> guardedFrame(marker: CallMarker, block: suspend CoroutineScope.() -> T): T =
    if (currentCoroutineContext().fold(false) { found, element -> found || element is ThreadContextElement<*> })
        withContext(marker, block)
    else scopedFrame(marker, block)
