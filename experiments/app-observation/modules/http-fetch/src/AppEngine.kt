@file:OptIn(ExperimentalWasmJsInterop::class)

package http.app

import arrow.fx.coroutines.resource.context.install
import http.fetch.fetchClient
import http.fetch.fetchHandler
import http.fetch.nodeServer
import kotlin.js.Promise
import kotlinx.coroutines.*

fun node(host: String = "127.0.0.1"): ServerEngine = ServerEngine { port ->
    Engine(client = { fetchClient() }) { handler, _ -> nodeServer(handler, port, host) }
}

typealias FetchHandler = (JsAny) -> Promise<JsAny?>

/** The runtime delivers requests to this callback. The binding owns its in-flight exchanges. */
fun fetch(): Engine<FetchHandler> = Engine(client = { fetchClient() }) { handler, _ ->
    val exchanges = install({ SupervisorJob() }) { job, _ -> job.cancelAndJoin() }
    fetchHandler(CoroutineScope(currentCoroutineContext() + exchanges), handler)
}
