package http.netty

import http.ConnectionFailed
import http.WebSocket
import http.WebSocketMessage
import http.WebSocketUpgrade
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelFuture
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.handler.codec.TooLongFrameException
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.HttpHeaders
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame
import io.netty.handler.codec.http.websocketx.Utf8FrameValidator
import io.netty.handler.codec.http.websocketx.WebSocketFrame
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator
import io.netty.handler.codec.http.websocketx.WebSocketServerHandshaker13
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull

// On the event loop, after the complete bodyless request. Netty switches out the HTTP codec
// as soon as the handshake response is written (RFC 6455, 4.2).
internal suspend fun ChannelHandlerContext.upgrade(head: HttpRequest, headers: HttpHeaders, upgrade: WebSocketUpgrade): NettySocket {
    val channel = channel()
    val socket = NettySocket(channel)
    val limit = upgrade.maxMessageBytes
    pipeline().addBefore(name(), "utf8", Utf8FrameValidator())
    pipeline().addBefore(name(), "messages", WebSocketFrameAggregator(limit))
    pipeline().replace(this.handler(), "websocket", socket)
    if (head is WebSocketConnect) {
        channel.acceptWebSocket(headers, limit, socket)
        channel.read()
        return socket
    }
    val full = DefaultFullHttpRequest(head.protocolVersion(), head.method(), head.uri())
    try {
        full.headers().set(head.headers())
        val handshake = WebSocketServerHandshaker13(head.uri(), null, false, limit)
        handshake.handshake(channel, full, headers, channel.newPromise()).done()
    } finally {
        full.release()
    }
    channel.read()
    return socket
}

internal class NettySocket(private val channel: io.netty.channel.Channel, private val client: Boolean = false) :
    SimpleChannelInboundHandler<WebSocketFrame>(), WebSocket, Stoppable {
    // Both sides disable auto-read. Buffer only what one network read decoded, then
    // wait for the consumer before reading again. Partial frames still need more bytes.
    private val incoming = Channel<WebSocketMessage>(Channel.UNLIMITED)
    private val closing = AtomicBoolean()
    internal val isClosing: Boolean get() = closing.get()
    private var queued = 0

    override suspend fun receive(): WebSocketMessage? {
        val next = incoming.receiveCatching()
        next.exceptionOrNull()?.let { throw it }
        val message = next.getOrNull() ?: return null
        channel.eventLoop().onLoop { if (--queued == 0) channel.read() }
        return message
    }

    override suspend fun send(message: WebSocketMessage) {
        check(!closing.get()) { "The WebSocket is closing" }
        val frame = when (message) {
            is WebSocketMessage.Text -> TextWebSocketFrame(message.text)
            is WebSocketMessage.Binary -> BinaryWebSocketFrame(message.bytes.asByteBuf())
        }
        channel.writeAndFlush(frame).done()
    }

    suspend fun serve(upgrade: WebSocketUpgrade) {
        val job = currentCoroutineContext().job
        // A peer may close while the handler is suspended somewhere other than receive().
        channel.closeFuture().addListener { job.cancel() }
        try {
            upgrade.handle(this)
            closeNormally()
        } finally {
            channel.close()
        }
    }

    // RFC 6455, 7.1.2. Wait briefly for a peer close before releasing the channel.
    suspend fun closeNormally() {
        // RFC 6455, 7.1.1. Claim the close and enqueue it on the same loop that handles
        // the peer's close. Otherwise the peer can finish the channel between those two steps.
        var written: ChannelFuture? = null
        channel.eventLoop().submit(Runnable {
            if (closing.compareAndSet(false, true)) {
                written = channel.writeAndFlush(CloseWebSocketFrame(1000, ""))
                channel.read()
            }
        }).done()
        written?.done()
        withTimeoutOrNull(5000) { channel.closeFuture().done() }
    }

    override fun channelReadComplete(ctx: ChannelHandlerContext) {
        if (queued == 0 || closing.get()) ctx.read()
    }

    // RFC 6455, 5.5. Let Netty release each incoming frame after the callback.
    override fun channelRead0(ctx: ChannelHandlerContext, frame: WebSocketFrame) {
        when {
            frame is CloseWebSocketFrame -> {
                if (closing.compareAndSet(false, true)) ctx.writeAndFlush(frame.retain()).addListener { finish() }
                else finish()
                incoming.close()
            }
            closing.get() -> return
            frame is PingWebSocketFrame -> ctx.writeAndFlush(PongWebSocketFrame(frame.content().retain()))
            frame is TextWebSocketFrame -> offer(WebSocketMessage.Text(frame.text()))
            frame is BinaryWebSocketFrame -> offer(WebSocketMessage.Binary(frame.content().toByteString()))
        }
    }

    private fun offer(message: WebSocketMessage) {
        queued++
        incoming.trySend(message)
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        if (client && closing.compareAndSet(false, true)) incoming.close(ConnectionFailed("The WebSocket ended without a close frame"))
        else incoming.close()
        ctx.fireChannelInactive()
    }

    override fun closeWhenIdle() = end(1001)

    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        val failure = if (client) ConnectionFailed("The WebSocket failed: ${cause.message}", cause) else null
        if (cause is TooLongFrameException) return end(1009, failure)
        // The awakened receiver can finish its block immediately. It must not try to
        // send a second close on a channel the decoder has already closed.
        closing.set(true)
        incoming.close(failure)
        ctx.close()
    }

    private fun finish() {
        if (channel is io.netty.handler.codec.http2.Http2StreamChannel) channel.endWebSocketStream()
        else channel.close()
    }

    private fun end(code: Int, failure: Throwable? = null) {
        if (closing.compareAndSet(false, true)) channel.writeAndFlush(CloseWebSocketFrame(code, "")).addListener { finish() }
        incoming.close(failure)
    }
}
