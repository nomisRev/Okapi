@file:OptIn(
    kotlinx.coroutines.InternalCoroutinesApi::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
    kotlinx.coroutines.DelicateCoroutinesApi::class,
)

package experiment

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.Continuation
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlinx.coroutines.*

// A stand-in for the private http.Exchange. Deliberately cannot take a dispatcher, Job or thread element.
internal class CallMarker : AbstractCoroutineContextElement(CallMarker) {
    companion object Key : CoroutineContext.Key<CallMarker>
}

// 1. Keep the entry check but share the caller's job. No lexical wait for children.
internal suspend fun <T> contextOnly(marker: CallMarker, block: suspend () -> T): T =
    suspendCoroutineUninterceptedOrReturn { caller ->
        caller.context.ensureActive()
        block.startCoroutineUninterceptedOrReturn(object : Continuation<T> {
            override val context = caller.context + marker
            override fun resumeWith(result: Result<T>) = caller.resumeWith(result)
        })
    }

// 2. A raw callback entry with an explicit child of the server supervisor.
// The job can complete on cancellation before the continuation runs its finally block.
internal fun CoroutineScope.ownedLaunch(block: suspend CoroutineScope.() -> Unit): Job {
    val parent = coroutineContext
    val job = Job(parent.job)
    val completion = object : Continuation<Unit>, CoroutineScope {
        override val context = parent + job
        override val coroutineContext get() = context

        override fun resumeWith(result: Result<Unit>) {
            val failure = result.exceptionOrNull()
            if (failure == null) job.complete()
            else {
                job.completeExceptionally(failure)
                if (failure !is CancellationException) handleCoroutineException(context, failure)
            }
        }
    }
    val result = try {
        block.startCoroutineUninterceptedOrReturn(completion, completion)
    } catch (failure: Throwable) {
        completion.resumeWith(Result.failure(failure))
        return job
    }
    if (result !== COROUTINE_SUSPENDED) completion.resumeWith(Result.success(Unit))
    return job
}

// 3. Specialize launch(EmptyCoroutineContext, UNDISPATCHED) for a fixed server scope.
// On 1.11.0 identity means no debug ID or default dispatcher was added. Never probe a copyable
// element by copying it. Recompute the context per launch in all those cases.
internal class PreparedLaunch(private val scope: CoroutineScope) {
    private val base = scope.coroutineContext
    internal val reusable = base[ContinuationInterceptor] != null &&
        !base.fold(false) { found, element -> found || element is CopyableThreadContextElement<*> } &&
        scope.newCoroutineContext(EmptyCoroutineContext) === base

    fun start(block: suspend CoroutineScope.() -> Unit): Job {
        val context = if (reusable && scope.coroutineContext === base) base
            else scope.newCoroutineContext(EmptyCoroutineContext)
        val child = RequestCoroutine(context)
        child.start(CoroutineStart.UNDISPATCHED, child, block)
        return child
    }

    // Same failure route as StandaloneCoroutine. AbstractCoroutine and handleCoroutineException
    // are internal APIs. Keep this experiment out of the engines.
    private class RequestCoroutine(parent: CoroutineContext) :
        AbstractCoroutine<Unit>(parent, initParentJob = true, active = true) {
        override fun handleJobException(exception: Throwable): Boolean {
            handleCoroutineException(context, exception)
            return true
        }
    }
}
