import arrow.fx.coroutines.ResourceScope
import http.*
import http.app.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

internal fun signalTest(): Boolean = js("typeof process !== 'undefined' && process.argv.includes('--signal-test')")

/** The parent in signal.mjs waits for an in-flight request before sending SIGTERM. */
internal fun runSignalTest() {
    val closing = CompletableDeferred<Unit>()
    val app = serve {
        contextOf<ResourceScope>().onRelease { println("released dependency") }
        server.launch(start = UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                println("stopped worker")
            }
        }
        [Endpoint.get("slow").returns(ok(text())).server {
            println("entered")
            closing.await()
            "done"
        }]
    }
    val node = node()
    val engine = Engine(node.client) { handler, clock ->
        val resources = contextOf<ResourceScope>()
        resources.onRelease { println("closed listener") }
        val listener = node.bind(handler, clock)
        resources.onRelease { closing.complete(Unit) }
        println("port ${listener.port}")
    }
    app.run(engine, drain = 1.seconds, timeout = 10.seconds)
}
