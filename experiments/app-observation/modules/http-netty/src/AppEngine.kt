package http.app

import http.netty.ContextCapture
import http.netty.nettyClient
import http.netty.nettyServer
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

fun netty(grace: Duration = 5.seconds, capture: ContextCapture? = null, host: String = "0.0.0.0"): ServerEngine = ServerEngine { port ->
    Engine(client = { nettyClient() }) { handler, clock ->
        nettyServer(handler, port, host, context = capture ?: EmptyCoroutineContext, grace = grace, clock = clock)
    }
}
