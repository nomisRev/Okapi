@file:OptIn(ExperimentalWasmJsInterop::class)

package http.cloudflare

import http.HttpHandler
import http.fetch.fetchHandler
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.js.Promise
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.plus
import kotlinx.coroutines.promise

/** The default export of a Worker module. Cloudflare supplies all three arguments. */
external interface Worker : JsAny {
    fun fetch(request: JsAny, env: JsAny, ctx: ExecutionContext): Promise<JsAny?>
}

external interface ExecutionContext : JsAny {
    fun waitUntil(promise: Promise<JsAny?>)
}

private fun module(fetch: (JsAny, JsAny, ExecutionContext) -> Promise<JsAny?>): Worker = js("({ fetch })")

private class Invocation(val ctx: ExecutionContext, val scope: CoroutineScope) :
    AbstractCoroutineContextElement(Invocation) {
    companion object Key : CoroutineContext.Key<Invocation>
}

/**
 * Start work that may outlive this response. The promise belongs to this invocation's waitUntil.
 * It can run before the response is sent. Cloudflare limits its lifetime, so use a queue for durable work.
 */
suspend fun background(block: suspend () -> Unit) {
    val invocation = checkNotNull(currentCoroutineContext()[Invocation]) { "background requires a Worker request" }
    invocation.ctx.waitUntil(invocation.scope.promise {
        keepAlive()
        block()
        null
    })
}

private val report = CoroutineExceptionHandler { _, error -> error.printStackTrace() }

/**
 * Construct the routes on first use and reuse them while Cloudflare supplies the same bindings.
 * Keep request bodies, in-flight I/O and the execution context out of the shared handler.
 */
fun <Env : JsAny> workerApp(build: (Env) -> HttpHandler): Worker {
    var bindings: JsAny? = null
    var cached: HttpHandler? = null
    return module { request, env, ctx ->
        val handler = cached?.takeIf { bindings == env } ?: build(env.unsafeCast()).also {
            bindings = env
            cached = it
        }
        // The exchange and waitUntil work share a dispatcher. Cancelling one must not cancel the other.
        val scope = CoroutineScope(SupervisorJob() + RequestDispatcher() + report)
        fetchHandler(scope + Invocation(ctx, scope)) { incoming ->
            keepAlive()
            handler(incoming)
        }(request)
    }
}

// workerd considers a request hung if its only pending work is waiting for another
// request (issue 9). A timer counts as pending I/O. It shouldn't have to fire.
// The exchange job ends after the last streamed byte or cancellation, which can be
// much later than the resolution of the fetch promise.
private fun startTimer(): JsAny = js("setInterval(() => {}, 3600000)")
private fun stopTimer(timer: JsAny): Unit = js("clearInterval(timer)")

private suspend fun keepAlive() {
    val timer = startTimer()
    currentCoroutineContext().job.invokeOnCompletion { stopTimer(timer) }
}

/** A Worker that needs no bindings. */
fun workerApp(build: () -> HttpHandler): Worker = workerApp<JsAny> { _ -> build() }
