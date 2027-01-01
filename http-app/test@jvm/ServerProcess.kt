package http.app

import arrow.fx.coroutines.ResourceScope
import http.*
import http.netty.nettyClient
import http.netty.nettyServer
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

/** Run in a child JVM so the test can signal the real process entry point. */
internal object ServerProcess {
    @JvmStatic
    fun main(args: Array<String>) {
        val mode = args.single()
        val host = "127.0.0.1"
        val drain = if (mode == "finish") 1.seconds else Duration.ZERO
        val timeout = if (mode == "timeout") 1.seconds else 15.seconds
        val closed = CompletableDeferred<Unit>()
        val app = serve {
            contextOf<ResourceScope>().onRelease { println("closed dependency") }
            server.launch(start = UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    println("stopped worker")
                }
            }
            val client = contextOf<HttpClient>()
            [
                Endpoint.get("ping").returns(ok(text())).server { "pong" },
                Endpoint.get("slow").returns(ok(text())).server {
                    println("entered")
                    if (mode == "grace") {
                        try {
                            awaitCancellation()
                        } finally {
                            println("cancelled request")
                        }
                    }
                    closed.await()
                    val body = client(Request(Method.GET, ["data"])).body.decodeToString()
                    println("called upstream")
                    body
                },
            ]
        }
        val engine = Engine(client = {
            contextOf<ResourceScope>().onRelease { println("closed upstream") }
            val upstream = nettyServer({ Response(Status.Ok, body = Content("ok")) }, host = host)
            contextOf<ResourceScope>().onRelease { println("closed client") }
            nettyClient("http://$host:${upstream.port}")
        }) { handler, clock ->
            val resources = contextOf<ResourceScope>()
            resources.onRelease { println("closed listener") }
            val listener = nettyServer(handler, host = host, clock = clock,
                grace = if (mode == "grace") 200.milliseconds else 5.seconds, bootstrap = {
                    handler(object : ChannelInboundHandlerAdapter() {
                        override fun channelInactive(ctx: ChannelHandlerContext) {
                            ctx.fireChannelInactive()
                            closed.complete(Unit)
                        }
                    })
                })
            if (mode == "bind") {
                nettyServer(handler, port = listener.port, host = host)
                error("second bind succeeded")
            }
            if (mode == "timeout") resources.onRelease {
                println("stuck")
                awaitCancellation()
            }
            println("port ${listener.port}")
        }
        app.run(engine, drain = drain, timeout = timeout)
    }
}
