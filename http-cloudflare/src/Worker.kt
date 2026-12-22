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
    fun scheduled(trigger: JsAny, env: JsAny, ctx: ExecutionContext): Promise<JsAny?>
    fun queue(batch: JsAny, env: JsAny, ctx: ExecutionContext): Promise<JsAny?>
}

external interface ExecutionContext : JsAny {
    fun waitUntil(promise: Promise<JsAny?>)
}

private typealias Event<A> = (A, JsAny, ExecutionContext) -> Promise<JsAny?>

private fun module(fetch: Event<JsAny>, scheduled: Event<Trigger>, queue: Event<Batch>): Worker =
    js("({ fetch, scheduled, queue })")

private class App(val env: JsAny, val events: WorkerScope, val http: HttpHandler)

private fun invocation(ctx: ExecutionContext): CoroutineScope {
    // The exchange and waitUntil work share a dispatcher. Cancelling one must not cancel the other.
    val scope = CoroutineScope(SupervisorJob() + RequestDispatcher() + report)
    return scope + Invocation(ctx, scope)
}

private fun event(ctx: ExecutionContext, run: suspend () -> Unit): Promise<JsAny?> =
    invocation(ctx).promise {
        keepAlive()
        try {
            run()
        } catch (e: Throwable) {
            e.printStackTrace()
            throw e
        }
        null
    }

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
fun <Env : JsAny> workerApp(build: WorkerScope.(Env) -> HttpHandler): Worker {
    var cached: App? = null
    fun app(env: JsAny): App {
        cached?.let { if (it.env == env) return it }
        val events = WorkerScope()
        return App(env, events, events.build(env.unsafeCast())).also { cached = it }
    }

    return module(
        fetch = { request, env, ctx ->
            val handler = app(env).http
            fetchHandler(invocation(ctx)) { incoming ->
                keepAlive()
                handler(incoming)
            }(request)
        },
        scheduled = { trigger, env, ctx -> event(ctx) { app(env).events.scheduled(trigger) } },
        queue = { batch, env, ctx -> event(ctx) { app(env).events.consume(batch) } },
    )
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
fun workerApp(build: WorkerScope.() -> HttpHandler): Worker = workerApp<JsAny> { _ -> build() }
