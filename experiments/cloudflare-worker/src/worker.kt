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
 * Work that goes on after the response is sent. In a Worker it is given to `ctx.waitUntil`.
 * On a server that listens, it would be launched in the scope of the server, and stopping waits for it (S2).
 */
suspend fun afterResponse(block: suspend () -> Unit) {
    val later = currentCoroutineContext()[Later] ?: error("No engine runs this handler: nothing can run after its response.")
    later.launch(block)
}

/**
 * A Worker: [app] is made once from the bindings, when the first request brings them, and answers every request.
 * `export default { fetch: serve }`, where `serve` is this function.
 */
fun <Env : JsAny> worker(app: (Env) -> HttpHandler): (JsAny, Env, ExecutionContext) -> Promise<JsAny?> {
    val background = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    var handler: HttpHandler? = null
    return { request, env, ctx ->
        val made = handler ?: app(env).also { handler = it }
        // A scope without a job for each request: `fetchHandler` gives each exchange a root supervisor, which is
        // collected with it. In the library the element would go into the exchange, as `Connection` does.
        fetchHandler(CoroutineScope(Dispatchers.Default + Later(ctx, background)), made)(request)
    }
}
