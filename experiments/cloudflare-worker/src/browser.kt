@file:OptIn(ExperimentalWasmJsInterop::class, kotlin.js.ExperimentalJsExport::class, kotlinx.coroutines.DelicateCoroutinesApi::class)

import http.Method.GET
import http.Request
import http.ServerSentEvent
import http.WebSocketMessage.Binary
import http.WebSocketMessage.Text
import http.client
import http.fetch.fetchClient
import http.invoke
import kotlin.js.Promise
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.promise
import kotlinx.coroutines.withTimeout
import kotlinx.io.bytestring.encodeToByteString

/** Run the same Wasm application as a client from a page on the Worker's origin. */
@JsExport
fun browserStreams(): Promise<JsAny?> = GlobalScope.promise {
    withTimeout(10000) {
        val client = fetchClient()
        val feed = events.client(client)
        check(feed { it.toList() } == List(3) { ServerSentEvent(it, "tick", "$it") })
        client.webSocket(Request(GET, ["echo"])) {
            for (value in [Text("hello 🌎"), Binary("bytes".encodeToByteString()), Text("")]) {
                send(value)
                check(receive() == value)
            }
        }
    }
    null
}
