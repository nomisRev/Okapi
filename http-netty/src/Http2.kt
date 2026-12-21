package http.netty

import io.netty.buffer.ByteBuf
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelPipeline
import io.netty.handler.codec.ByteToMessageDecoder
import io.netty.handler.codec.http2.DefaultHttp2GoAwayFrame
import io.netty.handler.codec.http2.Http2CodecUtil
import io.netty.handler.codec.http2.Http2Error
import io.netty.handler.codec.http2.Http2FrameCodec
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import io.netty.handler.codec.http2.Http2MultiplexHandler
import io.netty.handler.codec.http2.Http2Settings
import io.netty.handler.codec.http2.Http2StreamChannel
import io.netty.handler.codec.http2.Http2StreamChannelOption
import io.netty.handler.codec.http2.Http2StreamFrameToHttpObjectCodec
import io.netty.handler.ssl.ApplicationProtocolConfig
import io.netty.handler.ssl.ApplicationProtocolConfig.Protocol
import io.netty.handler.ssl.ApplicationProtocolConfig.SelectedListenerFailureBehavior
import io.netty.handler.ssl.ApplicationProtocolConfig.SelectorFailureBehavior
import io.netty.handler.ssl.ApplicationProtocolNames
import io.netty.handler.ssl.SslHandler
import io.netty.handler.ssl.SslHandshakeCompletionEvent
import io.netty.util.ReferenceCountUtil
import io.netty.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.TimeSource

/**
 * What a client can send on a connection before anyone reads it, over all its streams. The default of HTTP/2 is that of one stream, 64 KiB, so one
 * upload that its handler leaves would hold up all the others of the connection. This is what Kestrel has.
 */
private const val CONNECTION_WINDOW = 1 shl 20

/** `h2`, and `http/1.1` for a client that does not know it (RFC 7301). */
internal val BOTH_VERSIONS = ApplicationProtocolConfig(
    Protocol.ALPN, SelectorFailureBehavior.NO_ADVERTISE, SelectedListenerFailureBehavior.ACCEPT,
    ApplicationProtocolNames.HTTP_2, ApplicationProtocolNames.HTTP_1_1,
)

/** A connection, in whatever version, that can be told that its server stops. */
internal interface Stoppable {
    fun closeWhenIdle()
}

internal fun ChannelHandlerContext.after(delay: Duration, block: () -> Unit): ScheduledFuture<*> =
    executor().schedule(block, delay.inWholeNanoseconds.coerceAtLeast(1), TimeUnit.NANOSECONDS)

/** What a connection becomes when its version is known. A connection that says nothing until [limit] is closed. */
internal class Versions(
    val limit: Duration,
    val stopping: AtomicBoolean,
    /** It is told how long it took to know. */
    val http1: ChannelPipeline.(spent: Duration) -> Unit,
    val http2: ChannelPipeline.() -> Unit,
)

/** Waits for the TLS handshake, in which the client and the server agree on a version. */
internal class AgreedOverTls(private val versions: Versions) : ChannelInboundHandlerAdapter(), Stoppable {
    private lateinit var ctx: ChannelHandlerContext
    private val began = TimeSource.Monotonic.markNow()
    private var timer: ScheduledFuture<*>? = null

    override fun handlerAdded(ctx: ChannelHandlerContext) {
        this.ctx = ctx
    }

    override fun channelActive(ctx: ChannelHandlerContext) {
        if (versions.stopping.get()) return closeWhenIdle()
        if (versions.limit.isFinite()) timer = ctx.after(versions.limit) { ctx.close() }
        ctx.read()
        ctx.fireChannelActive()
    }

    override fun userEventTriggered(ctx: ChannelHandlerContext, event: Any) {
        if (event is SslHandshakeCompletionEvent && event.isSuccess) {
            val pipeline = ctx.pipeline()
            val agreed = pipeline.get(SslHandler::class.java)?.applicationProtocol()
            if (agreed == ApplicationProtocolNames.HTTP_2) versions.http2(pipeline) else versions.http1(pipeline, began.elapsedNow())
            ctx.fireUserEventTriggered(event)
            pipeline.remove(this)
        } else ctx.fireUserEventTriggered(event)
    }

    override fun handlerRemoved(ctx: ChannelHandlerContext) {
        timer?.cancel(false)
    }

    override fun closeWhenIdle() {
        ctx.close()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        ctx.close()
    }
}

/**
 * Without TLS a client that speaks HTTP/2 just begins, with a preface that no request of HTTP/1.1 begins with (RFC 9113, 3.3 and 3.4).
 * The `Upgrade` of HTTP/1.1 that older clients offer is ignored: RFC 9113, 3.1, has taken it back.
 */
internal class KnownByPreface(private val versions: Versions) : ByteToMessageDecoder(), Stoppable {
    private val preface = Http2CodecUtil.connectionPrefaceBuf()
    private val began = TimeSource.Monotonic.markNow()
    private var context: ChannelHandlerContext? = null
    private var timer: ScheduledFuture<*>? = null

    override fun handlerAdded(ctx: ChannelHandlerContext) {
        context = ctx
    }

    override fun channelActive(ctx: ChannelHandlerContext) {
        if (versions.stopping.get()) return closeWhenIdle()
        if (versions.limit.isFinite()) timer = ctx.after(versions.limit) { ctx.close() }
        ctx.read()
        ctx.fireChannelActive()
    }

    override fun decode(ctx: ChannelHandlerContext, input: ByteBuf, out: MutableList<Any>) {
        val here = minOf(input.readableBytes(), preface.readableBytes())
        for (i in 0 until here) {
            if (input.getByte(input.readerIndex() + i) != preface.getByte(i)) return chosen(ctx) { versions.http1(this, began.elapsedNow()) }
        }
        if (here == preface.readableBytes()) chosen(ctx, versions.http2)
    }

    /** What was read so far goes to the handlers that are added here, as this one is removed. */
    private fun chosen(ctx: ChannelHandlerContext, version: ChannelPipeline.() -> Unit) {
        ctx.pipeline().version()
        ctx.pipeline().remove(this)
    }

    override fun handlerRemoved0(ctx: ChannelHandlerContext) {
        timer?.cancel(false)
        preface.release()
    }

    override fun closeWhenIdle() {
        context?.close()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        ctx.close()
    }
}

/**
 * Makes this the pipeline of a connection of HTTP/2. Each request is a stream, and each stream is a channel of its own, whose frames Netty turns into the
 * messages of HTTP/1.1. So a stream is served by a [ServerConnection] too, one that has one exchange: [stream] makes its pipeline.
 */
internal fun ChannelPipeline.http2(
    idleTimeout: Duration,
    maxHeaderSize: Int,
    configure: Http2FrameCodecBuilder.() -> Unit,
    stream: ChannelPipeline.() -> ServerConnection,
) {
    val settings = Http2Settings.defaultSettings().maxHeaderListSize(maxHeaderSize.toLong())
    val codec = Http2FrameCodecBuilder.forServer().initialSettings(settings).apply(configure).build()
    val connection = Http2ServerConnection(idleTimeout)
    addLast("http2", codec)
    addLast("streams", Http2MultiplexHandler(object : ChannelInitializer<Channel>() {
        override fun initChannel(channel: Channel) {
            // A stream is read when there is someone for what it brings, as a connection of HTTP/1.1 is: its client may send as much as was read.
            channel.config().isAutoRead = false
            connection.opened(channel, channel.pipeline().stream())
        }
    }))
    addLast("connection", connection)
    codec.widen()
    // The connection is read all the time: its frames are for all of its streams, and each stream holds back its own client.
    channel().config().isAutoRead = true
}

private fun Http2FrameCodec.widen() {
    val flow = connection().local().flowController()
    val all = connection().connectionStream()
    val more = CONNECTION_WINDOW - flow.windowSize(all)
    if (more > 0) flow.incrementWindowSize(all, more)
}

/**
 * Lets the client of this stream send what it was allowed to, and no more. It says whether the client has sent all of that, so that nothing of the
 * stream is on its way. Its connection can be what holds the client, when other streams have filled that.
 */
internal fun Channel.usedUp(): Boolean {
    config().setOption(Http2StreamChannelOption.AUTO_STREAM_FLOW_CONTROL, false)
    val connection = parent().pipeline().get(Http2FrameCodec::class.java)?.connection() ?: return true
    val flow = connection.local().flowController()
    val stream = connection.stream((this as Http2StreamChannel).stream().id()) ?: return true
    return flow.windowSize(stream) <= 0 || flow.windowSize(connection.connectionStream()) <= 0
}

/** The frames of an HTTP/1.1 request: what a stream has before `http`. */
internal fun ChannelPipeline.addStreamCodec() {
    addLast("codec", Http2StreamFrameToHttpObjectCodec(true))
}

/** What a connection of HTTP/2 does besides its streams: it is idle, and it stops. */
private class Http2ServerConnection(private val idleTimeout: Duration) : ChannelInboundHandlerAdapter(), Stoppable {
    private lateinit var ctx: ChannelHandlerContext

    /** Of the event loop, as the streams are. */
    private val open = HashSet<ServerConnection>()
    private var stopping = false
    private var quiet = System.nanoTime()
    private var timer: ScheduledFuture<*>? = null

    override fun handlerAdded(ctx: ChannelHandlerContext) {
        this.ctx = ctx
        if (idleTimeout.isFinite()) timer = ctx.after(idleTimeout / 4, ::idle)
    }

    fun opened(channel: Channel, stream: ServerConnection) {
        open += stream
        channel.closeFuture().addListener {
            open -= stream
            if (open.isEmpty()) {
                quiet = System.nanoTime()
                if (stopping) ctx.close()
            }
        }
    }

    /** One timer for all the streams, and not one for each request. */
    private fun idle() {
        if (open.isEmpty()) {
            val rest = idleTimeout - (System.nanoTime() - quiet).nanoseconds
            // Netty says GOAWAY as it closes.
            if (!rest.isPositive()) ctx.close() else timer = ctx.after(minOf(rest, idleTimeout / 4), ::idle)
        } else {
            // A stream that is ended here may leave the set at once.
            for (stream in open.toList()) stream.look()
            timer = ctx.after(idleTimeout / 4, ::idle)
        }
    }

    /** The client is told which of its requests are answered, and sends the others elsewhere (RFC 9113, 6.8). */
    override fun closeWhenIdle() {
        stopping = true
        ctx.writeAndFlush(DefaultHttp2GoAwayFrame(Http2Error.NO_ERROR))
        for (stream in open.toList()) stream.closeWhenIdle()
        if (open.isEmpty()) ctx.close()
    }

    /** What Netty tells of the connection: its settings, pings and the like, which it has answered. */
    override fun channelRead(ctx: ChannelHandlerContext, message: Any) {
        ReferenceCountUtil.release(message)
    }

    override fun handlerRemoved(ctx: ChannelHandlerContext) {
        timer?.cancel(false)
    }

    /** Netty has answered a fault of the connection already, with GOAWAY. */
    @Suppress("OVERRIDE_DEPRECATION")
    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        ctx.close()
    }
}
