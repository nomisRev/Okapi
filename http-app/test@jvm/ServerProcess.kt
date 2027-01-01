package http.app

import http.Content
import http.Method.GET
import http.Request
import http.Response
import http.Status
import http.decodeToString
import http.netty.nettyClient
import http.netty.nettyServer
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first

/** Run in a child JVM so the test can signal the real process entry point. */
internal object ServerProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        val mode = args.single()
        val host = "127.0.0.1"
        val drain = if (mode == "finish") 1.seconds else Duration.ZERO
        val timeout = if (mode == "timeout") 1.seconds else 15.seconds
        serverApp(drain, timeout) { lifecycle ->
            onRelease { println("closed upstream") }
            val upstream = nettyServer({ Response(Status.Ok, body = Content("ok")) }, host = host)
            onRelease { println("closed client") }
            val client = nettyClient("http://$host:${upstream.port}")
            if (mode == "bind") {
                nettyServer({ Response(Status.Ok) }, port = upstream.port, host = host)
                error("second bind succeeded")
            }

            val closed = CompletableDeferred<Unit>()
            onRelease { println("closed listener") }
            val listener = nettyServer({ request ->
                when (request.path.single()) {
                    "ready" -> {
                        lifecycle.ready.first { it }
                        Response(Status.Ok)
                    }
                    "slow" -> {
                        println("entered")
                        if (mode == "grace") {
                            try {
                                awaitCancellation()
                            } finally {
                                println("cancelled request")
                            }
                        }
                        lifecycle.ready.first { !it }
                        check(!closed.isCompleted)
                        println("draining")
                        closed.await()
                        val body = client(Request(GET, ["data"])).body.decodeToString()
                        println("called upstream")
                        Response(Status.Ok, body = Content(body))
                    }
                    else -> Response(Status.NotFound)
                }
            }, host = host, grace = if (mode == "grace") 200.milliseconds else 5.seconds, bootstrap = {
                handler(object : ChannelInboundHandlerAdapter() {
                    override fun channelInactive(ctx: ChannelHandlerContext) {
                        ctx.fireChannelInactive()
                        closed.complete(Unit)
                    }
                })
            })
            if (mode == "timeout") onRelease {
                println("stuck")
                awaitCancellation()
            }
            println("port ${listener.port}")
        }
    }
}
