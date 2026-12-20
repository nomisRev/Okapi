@file:OptIn(ExperimentalWasmJsInterop::class)

import http.HttpHandler
import http.fetch.fetchHandler
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.js.Promise
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.promise

// A prototype of issue 9: what would be in `http-fetch` (or `http-cloudflare`), written here so that it runs in workerd.

/** What Cloudflare gives a Worker for each request, besides the request: `ctx`. */
external interface ExecutionContext : JsAny {
    fun waitUntil(promise: Promise<JsAny?>)
}

/** Work that may go on after the response, for as long as the platform lets it: `ctx.waitUntil` in a Worker. */
class Later internal constructor(
    private val ctx: ExecutionContext,
    private val scope: CoroutineScope,
) : AbstractCoroutineContextElement(Later) {
    companion object Key : CoroutineContext.Key<Later>

    fun launch(block: suspend () -> Unit) = ctx.waitUntil(scope.promise { block(); null })
}

/**
 * Work that goes on after the response is sent: a plain function type, so `http` has nothing for it.
 * The Worker gives one that reads `ctx` of the request it runs in; a server that listens gives `scope::launch`.
 */
typealias AfterResponse = suspend (block: suspend () -> Unit) -> Unit

private val waitUntil: AfterResponse = { block ->
    val later = currentCoroutineContext()[Later] ?: error("Not in the exchange of a Worker: nothing can run after its response.")
    later.launch(block)
}

/**
 * A Worker: [app] is made once from the bindings, when the first request brings them, and answers every request.
 * `export default { fetch: serve }`, where `serve` is this function.
 */
fun <Env : JsAny> worker(app: (Env, AfterResponse) -> HttpHandler): (JsAny, Env, ExecutionContext) -> Promise<JsAny?> {
    val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    var handler: HttpHandler? = null
    return { request, env, ctx ->
        val made = handler ?: app(env, waitUntil).also { handler = it }
        // A scope without a job for each request: `fetchHandler` gives each exchange a root supervisor, which is
        // collected with it. In the library the element would go into the exchange, as `Connection` does.
        fetchHandler(CoroutineScope(Dispatchers.Default + Later(ctx, background)), made)(request)
    }
}
