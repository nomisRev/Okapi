@file:OptIn(ExperimentalWasmJsInterop::class)

package tickets

import arrow.fx.coroutines.resource.context.install
import http.*
import http.app.*
import http.fetch.fetchClient
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import observation.application
import observation.use

private fun asFetch(handler: FetchHandler): JsAny = js("(url, init) => handler(new Request(url, init))")

private fun streamRequest(): JsAny = js("new Request('https://tickets.example/live')")

private suspend fun checkShutdown() {
    val live = Endpoint(Method.GET, "live", ok(json.lines<Int>()))
    val events = mutableListOf<String>()
    val started = CompletableDeferred<Unit>()
    val app = application {
        install({ Unit }) { _, _ -> events += "release" }
        [live.server {
            flow {
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    events += "stop stream"
                }
            }
        }]
    }
    app.use(fetch()) { handle ->
        handle(streamRequest()).await()
        started.await()
        check(events.isEmpty())
    }
    val expected = ["stop stream", "release"]
    check(events == expected)
}

suspend fun main() {
    checkShutdown()
    priceList.use(node().onAnyPort()) { prices ->
        val priceOrigin = "http://127.0.0.1:${prices.port.number}"
        val office = performance(2)
        office.use(node().onAnyPort().withClient { fetchClient(priceOrigin) }) { listening ->
            context(fetchClient("http://127.0.0.1:${listening.port.number}")) { buyLastSeats() }
        }
        office.use(fetch().withClient { fetchClient(priceOrigin) }) { handle ->
            context(fetchClient("https://tickets.example", asFetch(handle))) { buyLastSeats() }
        }
    }
    println("Node and Fetch ticket scenarios passed")
}
