import http.Content
import http.Response
import http.Status
import http.app.serverApp
import http.fetch.nodeServer
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first

internal fun signalTest(): Boolean = js("typeof process !== 'undefined' && process.argv.includes('--signal-test')")

/** The parent in signal.mjs waits for an in-flight request before sending SIGTERM. */
internal fun runSignalTest() = serverApp(drain = 1.seconds, timeout = 10.seconds) { lifecycle ->
    onRelease { println("released dependency") }
    onRelease {
        check(!lifecycle.ready.value)
        println("closed listener")
    }
    val server = nodeServer({
        lifecycle.ready.first { it }
        println("entered")
        lifecycle.ready.first { !it }
        Response(Status.Ok, body = Content("unready"))
    }, host = "127.0.0.1")
    println("port ${server.port}")
}
