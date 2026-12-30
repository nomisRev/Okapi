package http.netty

import io.netty.bootstrap.ServerBootstrap
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import testing.Event

/** Observe the listening channel, not an accepted connection. Never blocks Netty's event loop. */
internal fun ServerBootstrap.closed(event: Event) {
    handler(object : ChannelInboundHandlerAdapter() {
        override fun channelInactive(ctx: ChannelHandlerContext) {
            ctx.fireChannelInactive()
            event.signal()
        }
    })
}
