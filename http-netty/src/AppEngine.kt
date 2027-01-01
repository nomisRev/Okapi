package http.app

import http.Port
import http.Server
import http.netty.nettyClient
import http.netty.nettyServer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Pass null for a free port. Use [Engine] directly for custom Netty configuration. */
fun netty(
    port: Port? = null,
    host: String = "0.0.0.0",
    grace: Duration = 5.seconds,
): Engine<Server> = Engine(client = { nettyClient() }) { handler, clock ->
    nettyServer(handler, port, host, grace = grace, clock = clock)
}
