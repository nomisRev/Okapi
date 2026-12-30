package http.netty

import arrow.fx.coroutines.ResourceScope
import http.LengthMismatch
import http.StreamOver
import http.Certificate
import http.Connection
import http.Port
import http.Scheme
import http.Status
import http.ConnectionFailed
import http.Content
import http.HttpHandler
import http.Method
import http.Request
import http.Trailers
import http.chunks
import http.Response
import http.Server
import http.framing
import http.originOrNull
import http.requestOrNull
import io.netty.bootstrap.ServerBootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInboundHandlerAdapter
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelOption
import io.netty.channel.ChannelPipeline
import io.netty.channel.EventLoopGroup
import io.netty.channel.MultiThreadIoEventLoopGroup
import io.netty.channel.group.ChannelGroup
import io.netty.channel.group.DefaultChannelGroup
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioServerSocketChannel
import io.netty.handler.codec.DateFormatter
import io.netty.handler.codec.TooLongFrameException
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpHeaders
import io.netty.handler.codec.http.DefaultHttpResponse
import io.netty.handler.codec.http.EmptyHttpHeaders
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.HttpDecoderConfig
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpHeaderValues
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpServerCodec
import io.netty.handler.codec.http.HttpServerExpectContinueHandler
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.DefaultLastHttpContent
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.codec.http.TooLongHttpHeaderException
import io.netty.handler.codec.http.TooLongHttpLineException
import io.netty.handler.codec.http2.DefaultHttp2ResetFrame
import io.netty.handler.codec.http2.Http2Error
import io.netty.handler.codec.http2.Http2Exception
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import io.netty.handler.codec.http2.Http2ResetFrame
import io.netty.util.ReferenceCountUtil
import io.netty.util.concurrent.GlobalEventExecutor
import io.netty.util.concurrent.ScheduledFuture
import java.net.InetSocketAddress
import java.time.ZoneId
import java.util.Date
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlinx.io.bytestring.ByteString

/** What is left of a request that was answered before it was read is read and dropped, up to this. Past it the connection ends. */
private const val DROPPED_AT_MOST = 1L shl 20

private const val ANSWERED = "The request is gone: its response was sent."

/** A body goes to a stream of HTTP/2 in pieces of the size of its frames. */
private const val PIECE = 16 * 1024

/**
 * Serves [handler] over HTTP/1.1 and HTTP/2, until the scope ends.
 *
 * An exchange is one coroutine: it calls [handler], and then it collects the stream of the response.
 * It runs on the thread of its connection, so a handler that blocks holds up the other connections of that thread.
 * Put the call that blocks in `withContext(Dispatchers.IO) { … }`, and that request pays for it alone. A dispatcher in [context] does it for
 * every handler, and costs every request a dispatch. A [kotlinx.coroutines.CoroutineExceptionHandler] in [context]
 * is told what a handler failed with: the client is told 500. A [Job] in [context] is refused: the exchanges are the server's own,
 * so that they end where the scope ends and not before.
 *
 * A client that goes away cancels its exchange. Where the scope ends, the server takes no new connection,
 * waits [grace] for the exchanges it is in, and cancels the ones that are left.
 *
 * With [tls] the server speaks only `https`, as the [Certificate] says it is, and the origins of its requests say so.
 *
 * ### HTTP/2
 *
 * With [tls] a client that offers HTTP/2 gets it, and any other gets HTTP/1.1 (ALPN). Without [tls] the server speaks HTTP/1.1, unless
 * [h2c] is given. A handler sees no difference. Under it there are some:
 *
 * - The requests of one connection are answered at the same time, and not one after another: 100 at most, each a stream. They
 *   run on the one thread of their connection, so a call that blocks outside `withContext` holds up the other requests of its client too.
 * - A handler or a client that ends early ends its stream, and the connection goes on with the others.
 * - A client can send 512 KiB of a request before its handler reads it, and almost 1 MiB on a connection, over all of its requests. So one upload that its
 *   handler does not read leaves room for others, and two can hold up every other upload of that connection until they end. The server reads
 *   some of each request ahead, which comes on top: about 1.6 MiB a connection, while its handlers read nothing. `http2 = { initialSettings().initialWindowSize(…) }` sets the first, and with it Netty makes the second almost twice as large: a client sends no more than
 *   that in one round trip, so a small one makes uploads slow.
 * - What is left of a request after its response is dropped, up to about 1 MiB, and then the client is told to stop. The connection goes on.
 *
 * ### A client that takes long
 *
 * A client that does nothing is closed after 75 seconds, as most servers do and Netty itself does not. How long a head may take has no limit
 * by default: a client that sends one a few bytes at a time holds its connection. A server that the internet reaches needs
 * [headersTimeout] too, or a proxy in front that has such a limit.
 *
 * | The client | Ended by | It is told |
 * |---|---|---|
 * | sends nothing after it connected | [headersTimeout] or [idleTimeout] | nothing; 408 over TLS, once the handshake is done |
 * | sends a head, and never its end | [headersTimeout], however it goes on; [idleTimeout], when it stops | 408 |
 * | sends no other request after a response | [idleTimeout] | nothing |
 * | stops in a body that the handler was not called for yet: its length is said, and is 64 KiB at most | [idleTimeout] | 408 |
 * | stops in a body that the handler reads | [idleTimeout] | nothing: the connection ends, and the handler is cancelled |
 * | stops reading a response | [idleTimeout], up to a quarter later than it says | nothing: the connection ends, and the exchange is cancelled |
 *
 * In HTTP/2 the last three end the stream and not its connection. A connection without a stream is closed after [idleTimeout], and one that does not say its version after
 * the shorter of the two.
 *
 * Never ended by either: a handler that is slow, a response that is quiet, as a stream of events is, and a client that is
 * slow but goes on. So a client that sends a body, or reads a response, a few bytes at a time holds its connection for as long as it likes:
 * a limit for that is one of a proxy. How long a handler may take is `withTimeout` in it. In HTTP/2 the server sees a reader move only when it
 * has taken a whole piece of the response, a chunk of its stream or 16 KiB: one that takes longer than [idleTimeout] for that loses its stream,
 * which at 75 seconds is less than about 220 bytes a second.
 *
 * A client of HTTP/2 that takes nothing of its connection for [idleTimeout], while the server has something to send, loses the connection.
 *
 * Netty's own `ReadTimeoutHandler` and `IdleStateHandler`, put in [pipeline], do not do this. They see bytes and not requests, so they also
 * end a client that is silent because it waits for the handler.
 *
 * ### The configuration of Netty
 *
 * Netty is configured with its own types, and has its own defaults. [bootstrap], [ssl] and [decoder] are called once, before the
 * server listens, and [pipeline] for each connection, on its thread. What a handler can rely on (`docs/engines.md`) holds for as long as they
 * leave the handlers of the engine as they are.
 *
 * @param port `null` for any port that is free: [Server.port] says which.
 * @param headersTimeout how long the head of a request may take in all, from its first byte, or from the start of the connection for the
 *   first one: a TLS handshake is a part of that. The time between two requests is not, and neither is the body.
 * @param idleTimeout how long the server waits for a client that does nothing, while it is the client's turn: between two requests, for more
 *   of a body that the handler reads, and to take more of a response. It is not a limit on a whole request or response. Behind a proxy or a load
 *   balancer it is longer than theirs, or the server can close a connection as they send a request on it: 75 seconds is longer than the 60 that
 *   many have. `Duration.INFINITE` for no limit.
 * @param chunksPerYield positive number of streamed response chunks between cooperative yields, including empty chunks.
 *   Smaller values let other work run sooner; larger values reduce scheduling overhead. Applies to HTTP/1.1 and HTTP/2.
 * @param clock the time that a response says it was made at, in `Date`. A handler that sets a `Date` of its own keeps it. The timeouts do not use this clock:
 *   they measure how long something takes.
 * @param bootstrap options of the sockets, or an event loop group or a channel of your own. A channel of another transport needs the
 *   group of that transport. A group that is given is not shut down with the server: that is for who made it.
 *   `AUTO_READ` and the `childHandler` are the engine's: they are set after this, over yours.
 * @param ssl the TLS of the server, after the certificate of [tls]: `{ trustManager(ca).clientAuth(ClientAuth.REQUIRE) }`. Without [tls]
 *   it is an [IllegalArgumentException], and not a server without TLS. Its `applicationProtocolConfig` is what [http2] says: leave it alone.
 * @param http2 the settings of HTTP/2, after those of the engine: `{ initialSettings().maxConcurrentStreams(250) }`. `null` for no HTTP/2.
 *   It is called for each connection.
 * @param h2c HTTP/2 without TLS, next to HTTP/1.1 on the same port. It is for a proxy or a service mesh that ends TLS and speaks HTTP/2 to the
 *   server, as gRPC does; no browser speaks it. The client has to know that the server does: the `Upgrade` from HTTP/1.1 is not answered (RFC 9113, 3.1).
 * @param decoder the limits of the parser: `{ setMaxHeaderSize(32 * 1024) }`. Past them the client is told 414 or 431. It has no limit for a body.
 *   Of these HTTP/2 has the size of the headers, and [http2] has the others.
 * @param pipeline the handlers of a connection of HTTP/1.1, and of each request of HTTP/2, which has a pipeline of its own. It is called when the engine has
 *   added its own: `tls`, with [tls] and HTTP/1.1, then `codec`, `continue` and `http`. `http` takes every message, so a handler of yours comes before it, and one that is added last sees nothing:
 *   `{ addBefore("http", "mine", Mine()) }`. It has to pass on the reads and the messages one by one, as they come.
 * @throws IllegalArgumentException when a timeout or [chunksPerYield] is not more than zero, [ssl] comes without [tls], or [h2c] comes with [tls] or without [http2].
 */
context(resources: ResourceScope)
suspend fun nettyServer(
    handler: HttpHandler,
    port: Port? = null,
    host: String = "0.0.0.0",
    context: CoroutineContext = EmptyCoroutineContext,
    grace: Duration = 5.seconds,
    tls: Certificate? = null,
    headersTimeout: Duration = Duration.INFINITE,
    idleTimeout: Duration = 75.seconds,
    chunksPerYield: Int = 64,
    clock: Clock = Clock.System,
    bootstrap: ServerBootstrap.() -> Unit = {},
    ssl: (SslContextBuilder.() -> Unit)? = null,
    http2: (Http2FrameCodecBuilder.() -> Unit)? = {},
    h2c: Boolean = false,
    decoder: HttpDecoderConfig.() -> Unit = {},
    pipeline: ChannelPipeline.() -> Unit = {},
): Server {
    require(chunksPerYield > 0) { "chunksPerYield is $chunksPerYield. It must be more than zero." }
    require(headersTimeout.isPositive()) { "headersTimeout is $headersTimeout. It is more than zero, and Duration.INFINITE for none." }
    require(idleTimeout.isPositive()) { "idleTimeout is $idleTimeout. It is more than zero, and Duration.INFINITE for none." }
    require(ssl == null || tls != null) { "ssl configures the TLS of a server that has a certificate: give tls = Certificate(…) too." }
    require(!h2c || (tls == null && http2 != null)) { "h2c is HTTP/2 without TLS: it goes with neither tls = Certificate(…) nor http2 = null." }
    // As `flowOn` refuses one. It would be the parent of the exchanges in place of the server's supervisor: cancelling it ends them without their grace,
    // `stop` does not wait for them, and one handler that fails cancels it and with it every exchange after.
    require(context[Job] == null) { "context has a Job. A server ends where its scope ends, and its exchanges get their grace first: give the context without it, context.minusKey(Job)." }
    // A chain or a key that Netty cannot read fails here, before anything listens.
    val secure = tls?.let { SslContextBuilder.forServer(it.chain.byteInputStream(), it.privateKey.byteInputStream()).apply {
        if (http2 != null) applicationProtocolConfig(BOTH_VERSIONS)
        ssl?.invoke(this)
    }.build() }
    val parser = HttpDecoderConfig().apply(decoder)
    val date = DateHeader(clock)
    val listening = resources.install({
        Listening.start(host, port?.number ?: 0, bootstrap) { exchanges, stopping ->
            val scheme = if (secure != null) Scheme.Https else Scheme.Http
            fun ChannelPipeline.serve(connection: ServerConnection): ServerConnection {
                addLast("continue", HttpServerExpectContinueHandler())
                addLast("http", connection)
                pipeline()
                return connection
            }
            fun ChannelPipeline.http1(): ServerConnection {
                addLast("codec", HttpServerCodec(parser))
                return serve(ServerConnection(handler, exchanges, context, stopping, date, chunksPerYield, scheme, headersTimeout, idleTimeout))
            }
            if (secure != null) addLast("tls", secure.newHandler(channel().alloc()))
            if (http2 == null || (secure == null && !h2c)) {
                http1()
            } else {
                val versions = Versions(minOf(headersTimeout, idleTimeout), stopping, http1 = { spent -> http1().start(spent) }, http2 = {
                    http2(idleTimeout, parser.maxHeaderSize, http2) {
                        addLast("codec", ServerStreamCodec(it))
                        serve(ServerConnection(handler, exchanges, context, stopping, date, chunksPerYield, scheme, idleTimeout = idleTimeout, stream = true))
                    }
                })
                addLast("version", if (secure != null) AgreedOverTls(versions) else KnownByPreface(versions))
            }
        }
    }) { server, _ -> server.stop(grace) }
    return Server(Port(listening.port))
}

private class Listening(
    /** `null` when the group is not the server's own. */
    private val group: EventLoopGroup?,
    private val acceptor: Channel,
    private val connections: ChannelGroup,
    private val exchanges: CompletableJob,
    private val stopping: AtomicBoolean,
) {
    val port: Int get() = (acceptor.localAddress() as InetSocketAddress).port

    suspend fun stop(grace: Duration) {
        stopping.set(true)
        acceptor.close().done()
        for (channel in connections) channel.eventLoop().execute { for (named in channel.pipeline()) (named.value as? Stoppable)?.closeWhenIdle() }
        // Until every exchange has ended and every connection has closed. An exchange can begin during grace: the handler of
        // a request whose length is said is called when the rest of it arrives, and its connection stays open until then.
        withTimeoutOrNull(grace) {
            while (true) {
                val running = exchanges.children.toList()
                // Not `toList()`: that of one element takes the first of an iterator, which has none when the connection closed meanwhile.
                val open = ArrayList(connections)
                if (running.isEmpty() && open.isEmpty()) break
                running.joinAll()
                for (channel in open) channel.closeFuture().done()
            }
        }
        exchanges.cancelAndJoin()
        connections.close().done()
        group?.shutdownGracefully(0, 0, TimeUnit.SECONDS)?.done()
    }

    companion object {
        suspend fun start(
            host: String,
            port: Int,
            configure: ServerBootstrap.() -> Unit,
            connection: ChannelPipeline.(exchanges: Job, stopping: AtomicBoolean) -> Unit,
        ): Listening {
            // The first line that is logged reads the time zones of the JDK from a file. A server that has run out of descriptors cannot open it: the
            // logger throws an Error, and that ends the event loop that accepts connections.
            ZoneId.systemDefault().rules
            val bootstrap = ServerBootstrap().childOption(ChannelOption.TCP_NODELAY, true).apply(configure)
            // Netty refuses a second group and a second channel: these are for a bootstrap that was given none.
            if (bootstrap.config().channelFactory() == null) bootstrap.channel(NioServerSocketChannel::class.java)
            val group = if (bootstrap.config().group() == null) MultiThreadIoEventLoopGroup(NioIoHandler.newFactory()).also(bootstrap::group) else null
            val connections = DefaultChannelGroup(GlobalEventExecutor.INSTANCE)
            val exchanges = SupervisorJob()
            val stopping = AtomicBoolean()
            // A connection is read when there is someone for what it brings: that is the backpressure of a body.
            bootstrap.childOption(ChannelOption.AUTO_READ, false)
                .childHandler(object : ChannelInitializer<SocketChannel>() {
                    override fun initChannel(channel: SocketChannel) {
                        connections.add(channel)
                        channel.pipeline().connection(exchanges, stopping)
                    }
                })
            try {
                val bound = bootstrap.bind(host, port)
                bound.done()
                return Listening(group, bound.channel(), connections, exchanges, stopping)
            } catch (e: Throwable) {
                group?.shutdownGracefully(0, 0, TimeUnit.SECONDS)
                throw e
            }
        }
    }
}

/** The `Date` of the responses of a server (RFC 9110, 6.6.1). It names a second, so its text is made once for each. */
internal class DateHeader(private val clock: Clock) {
    private class Second(val epoch: Long, val text: String)

    @Volatile
    private var last: Second? = null

    fun text(): String {
        val now = clock.now().epochSeconds
        last?.let { if (it.epoch == now) return it.text }
        return DateFormatter.format(Date(now * 1000)).also { last = Second(now, it) }
    }
}

/** A write that failed is a client that is gone. It ends the exchange, and it is nobody's failure. */
private class Gone(cause: Throwable) : CancellationException("The client is gone") {
    init {
        initCause(cause)
    }
}

/**
 * One connection. Everything here runs on the event loop of the connection, but [answer] and [write]:
 * they are the coroutine of an exchange, and they touch the connection only through Netty and [onLoop].
 */
internal class ServerConnection(
    private val handler: HttpHandler,
    private val exchanges: Job,
    private val context: CoroutineContext,
    private val stopping: AtomicBoolean,
    private val date: DateHeader,
    private val chunksPerYield: Int,
    /** What the connection speaks, for the origin of its requests. */
    private val scheme: Scheme = Scheme.Http,
    private val headersTimeout: Duration = Duration.INFINITE,
    internal val idleTimeout: Duration = Duration.INFINITE,
    /** This is a stream of HTTP/2, which has one exchange and ends with it. Its connection has the timer, and calls [look]. */
    private val stream: Boolean = false,
) : ChannelInboundHandlerAdapter(), Stoppable {
    private lateinit var ctx: ChannelHandlerContext
    private lateinit var scope: CoroutineScope

    /** Without a dispatcher of its own a handler runs where its request was read, and begins at once. */
    private val inline = context[ContinuationInterceptor] == null

    private var current: Exchange? = null

    /** What arrived for the next exchanges while this one is not over: [HttpRequest] and [Chunk]. */
    private val later = ArrayDeque<Any>()
    private var replaying = false

    /** The connection is ending: nothing more is read or answered. */
    private var over = false

    /** A request has begun on this connection or stream. */
    private var begun = false

    /** The request of this stream was refused, and what it still sends is dropped: [dropped] bytes so far. */
    private var refused = false
    private var dropped = 0L

    /** A part of a head has arrived, and [headTimer] says when the rest has to be here. */
    private var partial = false
    private var headTimer: ScheduledFuture<*>? = null

    /** Something of a request came out of the codec since the last [channelReadComplete]. */
    private var decoded = false

    /** When the client last did something, or began to have something to do. It is kept only for [idleTimeout]. */
    private var moved = 0L
    private var idleTimer: ScheduledFuture<*>? = null

    /** What the connection had still to write, and how much of its first buffer was written, when [idle] last looked. */
    private var unwritten = 0L
    private var progress = 0L

    private class Chunk(val bytes: ByteString, val last: Boolean)

    private class Exchange(val head: HttpRequest, val request: Request) {
        /** The chunks that arrived before the handler was called. */
        var early = ArrayList<ByteString>(0)
        var body: Inbound? = null

        /** What this read brought of [body]. It is offered as one chunk: a client that sends a byte in each of its chunks costs no more than its bytes. */
        var arrived = ArrayList<ByteString>(0)
        var dispatched = false
        var job: Job? = null

        /** The request is all here. */
        var received = false

        /** The response is all sent. */
        var answered = false

        /** A part of the response is on its way to the client, and on a stream of HTTP/2 that is all that says so: it has no buffer to look at. */
        @Volatile
        var writing = false

        /** The last of the response was written. A stream of HTTP/2 ends as that is sent, which is before the exchange knows it. */
        @Volatile
        var written = false

        /** The handler waits for a chunk. */
        var wanting = false

        /** Bytes of the body that were read before the handler asked for them. */
        var ahead = 0L
        var dropped = 0L

        /** A short body of which the length is said is waited for, so that the handler gets it whole. */
        val waitsForWhole: Boolean = !HttpUtil.isTransferEncodingChunked(head) && HttpUtil.getContentLength(head, -1L) in 0..WHOLE_AT_MOST

        fun offer() {
            if (arrived.isEmpty()) return
            body?.offer(joined(arrived))
            arrived = ArrayList(0)
        }
    }

    override fun handlerAdded(ctx: ChannelHandlerContext) {
        this.ctx = ctx
        val peer = (ctx.channel().remoteAddress() as? InetSocketAddress)?.let { peer -> peer.address?.hostAddress?.takeIf { Port.valid(peer.port) }?.let { Connection(it, Port(peer.port)) } }
        scope = CoroutineScope(exchanges + ctx.executor().asCoroutineDispatcher() + (peer ?: EmptyCoroutineContext) + context)
    }

    override fun channelActive(ctx: ChannelHandlerContext) {
        start()
        ctx.fireChannelActive()
    }

    /** The connection is here. It is called for one that was already when its version was known, which is not told that it is active: [spent] is what that took. */
    fun start(spent: Duration = Duration.ZERO) {
        // Accepted as the server began to stop: it takes no request. A client sends the request of a stream that was refused again (RFC 9113, 8.7).
        if (stopping.get()) return if (stream) reset(Http2Error.REFUSED_STREAM) else end()
        moved()
        if (!stream) {
            awaitHead(headersTimeout - spent)
            if (idleTimeout.isFinite()) idleTimer = ctx.after(idleTimeout / 4, ::idle)
        }
        ctx.read()
    }

    private fun moved() {
        if (idleTimeout.isFinite()) moved = System.nanoTime()
    }

    private fun awaitHead(limit: Duration = headersTimeout) {
        if (headersTimeout.isInfinite() || headTimer != null) return
        headTimer = ctx.after(limit) { if (!over && current == null) late() }
    }

    /** The client did not send its request in time. One that sent a part of it is told so (RFC 9110, 15.5.9). */
    private fun late() {
        if (partial || current != null) refuse(HttpResponseStatus.REQUEST_TIMEOUT) else end()
    }

    /**
     * Netty has a handler for this, which knows bytes and not exchanges: it cuts a client that is silent because it waits for the handler.
     * This looks four times in each [idleTimeout], so that it sees whether a response moves.
     */
    private fun idle() {
        val rest = look()
        if (rest.isPositive()) idleTimer = ctx.after(minOf(rest, idleTimeout / 4), ::idle)
    }

    /** How long the client may go on doing nothing. When that is no time at all, this has ended the connection, or the stream. */
    fun look(): Duration {
        if (over) return Duration.ZERO
        val now = System.nanoTime()
        val exchange = current
        val buffer = ctx.channel().unsafe().outboundBuffer()
        val left = buffer?.totalPendingWriteBytes() ?: 0
        val written = buffer?.currentProgress() ?: 0
        val waiting = when {
            stream && exchange != null && exchange.writing -> true
            left > 0 -> left == unwritten && written == progress
            exchange == null || !exchange.dispatched || exchange.answered -> true
            else -> exchange.wanting && !exchange.received
        }
        unwritten = left
        progress = written
        if (!waiting) moved = now
        val rest = idleTimeout - (now - moved).nanoseconds
        when {
            rest.isPositive() -> {}
            // The handler was not called for this one, so nothing of an answer is out.
            left == 0L && (exchange == null || !exchange.dispatched) -> late()
            else -> end()
        }
        return rest
    }

    override fun channelRead(ctx: ChannelHandlerContext, message: Any) {
        decoded = true
        when (message) {
            // A request that is whole in one message: one without a body on a stream of HTTP/2, or what an aggregator of the user made.
            is FullHttpRequest -> try {
                val chunk = Chunk(message.content().toByteString(), last = true)
                accept(message)
                accept(chunk)
            } finally {
                message.release()
            }
            is HttpRequest -> accept(message)
            is HttpContent -> {
                val chunk = try {
                    if (message.decoderResult().isFailure) null else Chunk(message.content().toByteString(), message is LastHttpContent)
                } finally {
                    message.release()
                }
                if (chunk == null) end() else accept(chunk)
            }
            else -> ReferenceCountUtil.release(message)
        }
    }

    private fun accept(event: Any) {
        if (over) return
        // One exchange at a time, in the order of the requests. A client that does not wait for a response is made to.
        if (later.isNotEmpty() || (event is HttpRequest && current != null)) later += event else process(event)
    }

    private fun process(event: Any) {
        when (event) {
            is HttpRequest -> begin(event)
            is Chunk -> {
                val now = current
                // Netty takes a head that ends its stream and has no `:method` for trailers. Without a request before it, the request is malformed (RFC 9113,
                // 8.3.1), and its stream ends with PROTOCOL_ERROR (8.1.1).
                when {
                    now != null -> take(now, event)
                    refused -> drop(event)
                    stream && !begun -> malformed()
                }
            }
        }
    }

    private fun begin(head: HttpRequest) {
        begun = true
        partial = false
        headTimer?.cancel(false)
        headTimer = null
        val failure = head.decoderResult().cause()
        if (failure != null) {
            return refuse(
                when (failure) {
                    is TooLongHttpLineException -> HttpResponseStatus.REQUEST_URI_TOO_LONG
                    is TooLongHttpHeaderException -> HttpResponseStatus.REQUEST_HEADER_FIELDS_TOO_LARGE
                    is TooLongFrameException -> HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE
                    else -> HttpResponseStatus.BAD_REQUEST
                },
            )
        }
        // Any token is a method: one that no route declares goes to the routes like any other.
        val name = head.method().name()
        if (!Method.valid(name)) return refuse(HttpResponseStatus.BAD_REQUEST)
        val method = Method(name)
        // The codec of a stream tells its number and scheme in headers, and that it has a body in one that HTTP/2 does not have.
        val headers = if (stream) head.headers().copied { it != "x-http2-stream-id" && it != "x-http2-scheme" && it != "transfer-encoding" } else head.headers().copied()
        val hosts = head.headers().getAll(HttpHeaderNames.HOST)
        val origin = when {
            hosts.size == 1 -> originOrNull(scheme, hosts[0].trim()) ?: return refuse(HttpResponseStatus.BAD_REQUEST)
            // HTTP/1.0 had no `Host`. A request of HTTP/1.1 says which host it is for, and says it once (RFC 9112, 3.2).
            hosts.isEmpty() && !head.protocolVersion().isKeepAliveDefault -> null
            else -> return refuse(HttpResponseStatus.BAD_REQUEST)
        }
        val request = requestOrNull(method, utf8(head.uri()) ?: return refuse(HttpResponseStatus.BAD_REQUEST), headers, origin = origin)
            ?: return refuse(HttpResponseStatus.BAD_REQUEST)
        current = Exchange(head, request)
    }

    /** A request that this engine cannot read is not a request for the handler. */
    private fun refuse(status: HttpResponseStatus) {
        val response = DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, Unpooled.EMPTY_BUFFER)
        response.headers().set(HttpHeaderNames.DATE, date.text()).set(HttpHeaderNames.CONTENT_LENGTH, 0).set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
        if (!stream) {
            over = true
            ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE)
            return
        }
        // What the request still sends is dropped as that of one that was answered is: a reset now would have Netty answer each frame on its way
        // with a reset of its own, and end the connection of all the streams at more than 200 (see `take`).
        refused = true
        current = null
        ctx.writeAndFlush(response)
    }

    private fun drop(chunk: Chunk) {
        dropped += chunk.bytes.size
        when {
            chunk.last -> over = true
            dropped > DROPPED_AT_MOST -> if (ctx.channel().usedUp()) end()
        }
    }

    private fun malformed() {
        over = true
        reset(Http2Error.PROTOCOL_ERROR)
    }

    /** Ends a stream of HTTP/2 and says why. After a whole response [Http2Error.NO_ERROR] asks for no more of the request (RFC 9113, 8.1). */
    private fun reset(why: Http2Error) {
        ctx.writeAndFlush(DefaultHttp2ResetFrame(why)).addListener(ChannelFutureListener.CLOSE)
    }

    private fun take(exchange: Exchange, chunk: Chunk) {
        val body = exchange.body
        when {
            exchange.answered -> {
                exchange.dropped += chunk.bytes.size
                exchange.received = chunk.last
                when {
                    chunk.last && stream -> over = true
                    // A stream is reset when nothing of it is on its way. Netty answers each part that comes after the reset with an error, where RFC 9113, 5.1,
                    // says to ignore it, and ends the connection of all the streams at more than 200 of those in 30 seconds.
                    exchange.dropped > DROPPED_AT_MOST -> if (!stream || ctx.channel().usedUp()) end()
                    chunk.last -> next()
                }
            }
            body == null -> {
                if (chunk.bytes.size > 0) exchange.early += chunk.bytes
                if (chunk.last) {
                    exchange.received = true
                    if (!exchange.dispatched) dispatch(exchange, whole(exchange.early))
                }
            }
            else -> {
                if (chunk.bytes.size > 0) {
                    if (exchange.wanting) exchange.wanting = false else exchange.ahead += chunk.bytes.size
                    exchange.arrived += chunk.bytes
                }
                if (chunk.last) {
                    exchange.offer()
                    exchange.received = true
                    body.end()
                }
            }
        }
    }

    override fun channelReadComplete(ctx: ChannelHandlerContext) {
        moved()
        // Bytes came, no request is being read, and nothing came out of the codec: they are the beginning of a head.
        if (!decoded && current == null && !over && !refused) {
            partial = true
            awaitHead()
        }
        decoded = false
        current?.offer()
        if (!over) settle()
        ctx.fireChannelReadComplete()
    }

    /** After what a read brought: a request that is not whole is handed over as a stream, and the connection is read on when someone waits. */
    private fun settle() {
        val exchange = current
        if (exchange != null && !exchange.dispatched && !exchange.waitsForWhole) dispatch(exchange, streamed(exchange))
        if (over) return
        val now = current
        val read = when {
            // Between two requests: the next one, or the end of the connection.
            now == null -> true
            !now.dispatched -> true
            // While a request is answered the connection is read too. That is how a client that goes away is seen.
            now.received -> later.isEmpty()
            // A body that the handler does not ask for is read ahead, up to 64 KiB, so that a client that goes away is seen
            // then too (S9). A client that has sent more than that is held back until the handler reads (B4).
            else -> now.wanting || now.answered || now.ahead < WHOLE_AT_MOST
        }
        if (read) ctx.read()
    }

    private fun streamed(exchange: Exchange): Content {
        val inbound = Inbound(
            ctx.executor(),
            more = {
                if (current === exchange && !exchange.received && !over) {
                    exchange.ahead = 0
                    exchange.wanting = true
                    moved()
                    ctx.read()
                }
            },
            // A handler that stopped reading, and does something else, does not wait for the client any more.
            ended = { ctx.executor().onLoop { exchange.wanting = false } },
        )
        if (exchange.early.isNotEmpty()) inbound.offer(joined(exchange.early))
        exchange.early = ArrayList(0)
        exchange.body = inbound
        return Content.Stream(HttpUtil.getContentLength(exchange.head, -1L).takeIf { it >= 0 }, inbound.chunks)
    }

    private fun dispatch(exchange: Exchange, body: Content) {
        exchange.dispatched = true
        val request = if (body === Content.Empty) exchange.request else exchange.request.copy(body = body)
        exchange.job = scope.launch(start = if (inline) CoroutineStart.UNDISPATCHED else CoroutineStart.DEFAULT) { answer(exchange, request) }
    }

    private suspend fun answer(exchange: Exchange, request: Request) {
        var failure: Throwable? = null
        try {
            val [response, headers] = try {
                val answer = handler(request)
                val upgrade = answer.webSocket
                val response = when {
                    // RFC 6455, 4.2. Only a negotiated upgrade can end HTTP with a 101.
                    answer.status == Status.SwitchingProtocols && upgrade != null -> {
                        when {
                            stream && exchange.head !is WebSocketConnect -> Response(Status.BadRequest)
                            exchange.head.protocolVersion() != HttpVersion.HTTP_1_1 -> Response(Status.BadRequest)
                            else -> upgrade.refusal(request, extendedConnect = stream) ?: answer
                        }
                    }
                    // RFC 9110, 9.3.6. Any 2xx would open a tunnel even if the handler just returned a page.
                    exchange.head is WebSocketConnect && answer.status.kind == Status.Kind.Successful -> Response(Status.BadRequest)
                    // RFC 9110, 15.2. An interim response cannot be the final response.
                    answer.status.kind == Status.Kind.Informational -> error("The handler answered ${answer.status.code}, which is not a final response (RFC 9110, 15.2).")
                    else -> answer
                }
                // Netty refuses a header value that it cannot send (a space or a tab at its start, a control character, DEL)
                // with an `IllegalArgumentException`. Nothing is sent yet, so that fails as the handler did: 500, as Ktor
                // and Spring answer on Netty (issue 18).
                if (response.trailers !== Trailers.Empty && response.trailers !== Trailers.Unavailable && exchange.head.protocolVersion() != HttpVersion.HTTP_1_1 &&
                    exchange.head.method() != HttpMethod.HEAD && !response.status.bodiless && response.status != Status.ResetContent) {
                    throw UnsupportedOperationException("HTTP/1.0 cannot send response trailers")
                }
                response to nettyHeaders(response)
            } catch (e: Throwable) {
                // A cancellation that is not the exchange's own is a failure of the handler: a timeout it set, for one.
                if (e is CancellationException) currentCoroutineContext().ensureActive()
                failure = e
                Response(Status.InternalServerError).let { it to nettyHeaders(it) }
            }
            if (response.status == Status.SwitchingProtocols) {
                val upgrade = checkNotNull(response.webSocket)
                val socket = withContext(ctx.executor().asCoroutineDispatcher()) {
                    over = true
                    idleTimer?.cancel(false)
                    ctx.upgrade(exchange.head, headers, upgrade)
                }
                socket.serve(upgrade)
                return
            }
            val keep = write(exchange, response, headers)
            ctx.executor().onLoop { finished(exchange, keep) }
        } catch (e: Throwable) {
            // A response that was begun cannot be taken back. The connection ends, or the stream, and that is how the client knows.
            if (stream && e !is CancellationException) reset(Http2Error.INTERNAL_ERROR) else ctx.close()
            if (e is CancellationException && !currentCoroutineContext().isActive) throw e
            if (e !is Gone && failure == null) failure = e
        }
        // To the scope: the handler in the context of the server, or the one of the thread.
        failure?.let { throw if (it is CancellationException) IllegalStateException("The handler was cancelled, and not by its exchange", it) else it }
    }

    /** The headers of [response] but those of the framing, which [write] sets. Netty checks each value as it is added. */
    private fun nettyHeaders(response: Response): DefaultHttpHeaders {
        val headers = DefaultHttpHeaders()
        response.headers.forEach { name, value -> if (!framing(name) && !name.equals("Trailer", ignoreCase = true)) headers.add(name, value) }
        // RFC 9110, 6.6.2: announce known names before the body, without evaluating their values.
        if (response.trailers.names.isNotEmpty()) headers.set(HttpHeaderNames.TRAILER, response.trailers.names.joinToString(", "))
        // An origin server with a clock says when a response was made (RFC 9110, 6.6.1).
        if (!headers.contains(HttpHeaderNames.DATE)) headers.set(HttpHeaderNames.DATE, date.text())
        return headers
    }

    /** `true` when the connection can take another request after this response. */
    private suspend fun write(exchange: Exchange, response: Response, headers: DefaultHttpHeaders): Boolean {
        val channel = ctx.channel()
        val head = exchange.head
        val status = HttpResponseStatus.valueOf(response.status.code)
        var keep = HttpUtil.isKeepAlive(head) && !stopping.get()
        // To HEAD, and with these statuses, a response has no body, whatever the handler answered.
        // A 205 has none either: a server must not send content with it (RFC 9110, 15.3.6).
        val reset = response.status == Status.ResetContent
        val bodiless = head.method() == HttpMethod.HEAD || response.status.bodiless || reset
        val body = response.body
        val length: Long? = if (reset) 0L else when (body) {
            Content.Empty -> 0L
            is Content.Bytes -> body.bytes.size.toLong()
            is Content.Stream -> body.length
        }
        val trailers = !bodiless && response.trailers !== Trailers.Empty && response.trailers !== Trailers.Unavailable
        if (bodiless) headers.remove(HttpHeaderNames.TRAILER)
        if ((body is Content.Stream || trailers) && !bodiless) {
            when {
                // RFC 9112, 7.1.2: HTTP/1.1 trailers require chunked framing, even for a known length.
                trailers -> headers.set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED)
                length != null -> headers.set(HttpHeaderNames.CONTENT_LENGTH, length)
                head.protocolVersion().isKeepAliveDefault -> headers.set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED)
                // HTTP/1.0 has no chunks: the body ends where the connection ends.
                else -> keep = false
            }
            keepAlive(headers, head, keep)
            // The head goes out before the first chunk: a client of events waits for it.
            channel.writeAndFlush(DefaultHttpResponse(HttpVersion.HTTP_1_1, status, headers)).sent()
            var written = 0L
            var chunks = 0
            body.chunks().collect { chunk ->
                if (chunk.size > 0) {
                    written += chunk.size
                    if (length != null && written > length) throw LengthMismatch("response", length, written)
                    // The next chunk is asked for when this one is on the connection: a slow client is a slow stream.
                    exchange.writing = true
                    send(chunk).sent()
                    exchange.writing = false
                }
                // A completed write need not suspend. Let the event loop read resets
                // and sibling requests even for a producer of immediate or empty chunks.
                if (++chunks == chunksPerYield) {
                    chunks = 0
                    yield()
                }
            }
            if (length != null && written != length) throw LengthMismatch("response", length, written)
            val last = if (trailers) {
                val fields = response.trailers.await()
                DefaultLastHttpContent(Unpooled.EMPTY_BUFFER).also { content ->
                    fields.forEach { name, value -> content.trailingHeaders().add(name, value) }
                }
            } else LastHttpContent.EMPTY_LAST_CONTENT
            // A suspending trailer producer is still part of the response: a departing reader must cancel it.
            exchange.written = true
            channel.writeAndFlush(last).sent()
        } else {
            // To HEAD the length is the one the body would have.
            // Not in a 1xx and not in a 204, which have no body to have a length of (RFC 9110, 8.6). Not in a 304 either: one may say the length of
            // the 200 that it stands for, and only that (RFC 9110, 8.6), which the engine cannot know; and it should not (RFC 9110, 15.4.5).
            if (length != null && response.status.kind != Status.Kind.Informational && response.status != Status.NoContent && response.status != Status.NotModified) {
                headers.set(HttpHeaderNames.CONTENT_LENGTH, length)
            }
            keepAlive(headers, head, keep)
            exchange.writing = true
            exchange.written = true
            if (stream && body is Content.Bytes && !bodiless && body.bytes.size > PIECE) {
                channel.write(DefaultHttpResponse(HttpVersion.HTTP_1_1, status, headers))
                send(body.bytes)
                channel.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT).sent()
                return keep
            }
            val content = if (body is Content.Bytes && !bodiless) body.bytes.asByteBuf() else Unpooled.EMPTY_BUFFER
            channel.writeAndFlush(DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, content, headers, EmptyHttpHeaders.INSTANCE)).sent()
        }
        return keep
    }

    /** The future of the last write. On a stream of HTTP/2 each piece that the client takes says that it moves, and the pieces are not copies. */
    private fun send(chunk: ByteString): ChannelFuture {
        val channel = ctx.channel()
        val bytes = chunk.asByteBuf()
        if (!stream) return channel.writeAndFlush(DefaultHttpContent(bytes))
        while (true) {
            val last = bytes.readableBytes() <= PIECE
            val piece = DefaultHttpContent(if (last) bytes else bytes.readRetainedSlice(PIECE))
            val written = if (last) channel.writeAndFlush(piece) else channel.write(piece)
            written.addListener { moved() }
            if (last) return written
        }
    }

    /**
     * Says whether the connection is kept. A response to HTTP/1.1 says only `close`. One to HTTP/1.0, whose connections end
     * after each response unless both sides say otherwise, says `keep-alive` when it is kept (RFC 9112, 9.3 and C.2.2).
     */
    private fun keepAlive(headers: DefaultHttpHeaders, head: HttpRequest, keep: Boolean) {
        when {
            !keep -> headers.set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
            !head.protocolVersion().isKeepAliveDefault -> headers.set(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE)
            else -> headers.remove(HttpHeaderNames.CONNECTION)
        }
    }

    private suspend fun ChannelFuture.sent() {
        try {
            done()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw Gone(e)
        }
    }

    private fun finished(exchange: Exchange, keep: Boolean) {
        if (over) return
        exchange.answered = true
        moved()
        exchange.body?.drop(StreamOver(ANSWERED))
        when {
            // A stream ends by itself when both sides are done.
            stream && exchange.received -> over = true
            // Once the server stops, no request is taken after this one, even when its response was written before (RFC 9112, 9.3.2:
            // a client asks again for what a closed connection did not answer).
            !keep || stopping.get() -> end()
            exchange.received -> next()
            // What is left of the request is dropped as it arrives: see `take`.
            else -> ctx.read()
        }
    }

    /** The exchange is over: what arrived meanwhile is next. It is a loop, so that a thousand requests in one read are not a thousand calls deep. */
    private fun next() {
        current = null
        if (replaying) return
        replaying = true
        try {
            while (later.isNotEmpty() && !over) {
                if (later.first() is HttpRequest && current != null) break
                process(later.removeFirst())
            }
        } finally {
            replaying = false
        }
        if (!over) settle()
    }

    override fun closeWhenIdle() {
        if (stream && over) {
            ctx.channel().pipeline().get(NettySocket::class.java)?.closeWhenIdle()
            return
        }
        if (if (stream) current?.answered == true else current == null && later.isEmpty()) end()
    }

    private fun end() {
        over = true
        when {
            !stream -> ctx.close()
            // The client has its whole response, and is told that the rest of its request is not wanted (RFC 9113, 8.1).
            current?.answered == true || refused -> reset(Http2Error.NO_ERROR)
            // Closed, a stream whose last frame is written but not sent would say nothing, and keep what waits for the client (RFC 9113, 8.7).
            else -> reset(Http2Error.CANCEL)
        }
    }

    /** The connection of this stream is gone. */
    fun lost() {
        ctx.close()
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        over = true
        headTimer?.cancel(false)
        idleTimer?.cancel(false)
        current?.let { exchange ->
            // A stream of HTTP/2 ends as the last of its response is sent, and `finished` comes after that.
            val sent = stream && exchange.written
            if (sent) {
                exchange.body?.drop(StreamOver(ANSWERED))
            } else {
                exchange.body?.end(ConnectionFailed("The connection ended before the request did"))
                exchange.job?.cancel(CancellationException("The client is gone"))
            }
        }
        later.clear()
        ctx.fireChannelInactive()
    }

    /** The client gave up a stream of HTTP/2. Netty closes it when all that came before was read, and a handler that reads nothing would go on until then. */
    override fun userEventTriggered(ctx: ChannelHandlerContext, event: Any) {
        ctx.fireUserEventTriggered(event)
        // Once Netty has closed the stream, which it does after this: a close now would answer the reset with one, and RFC 9113, 5.4.2, says not to.
        if (stream && event is Http2ResetFrame) ctx.executor().execute { ctx.close() }
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        if (!stream) {
            ctx.close()
            return
        }
        // A request that is malformed ends its stream with the error that Netty gives it, and the other streams go on (RFC 9113, 8.1.1).
        over = true
        reset((cause as? Http2Exception ?: cause.cause as? Http2Exception)?.error() ?: Http2Error.INTERNAL_ERROR)
    }
}

/**
 * The target that Netty read one character for each byte, as the text that its bytes are. A target is ASCII (RFC 9112, 3.2); a client
 * that sends bytes past it sends UTF-8 (RFC 3987, 3.1), and Go and Deno read them so: `caf\u00c3\u00a9` is `café`. One that is not
 * UTF-8 is `null`, and refused. Issue 41, layer 4.
 */
internal fun utf8(target: String): String? {
    if (target.all { it.code < 0x80 }) return target
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
    return try {
        decoder.decode(java.nio.ByteBuffer.wrap(target.toByteArray(Charsets.ISO_8859_1))).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    }
}
