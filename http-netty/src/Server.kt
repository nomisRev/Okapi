package http.netty

import arrow.fx.coroutines.ResourceScope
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
import http.Response
import http.Server
import http.framing
import http.originOrNull
import http.requestOrNull
import io.netty.bootstrap.ServerBootstrap
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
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
import io.netty.handler.codec.TooLongFrameException
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpHeaders
import io.netty.handler.codec.http.DefaultHttpResponse
import io.netty.handler.codec.http.EmptyHttpHeaders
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
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.codec.http.TooLongHttpHeaderException
import io.netty.handler.codec.http.TooLongHttpLineException
import io.netty.util.ReferenceCountUtil
import io.netty.util.concurrent.GlobalEventExecutor
import io.netty.util.concurrent.ScheduledFuture
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.bytestring.ByteString

/** What is left of a request that was answered before it was read is read and dropped, up to this. Past it the connection ends. */
private const val DROPPED_AT_MOST = 1L shl 20

/**
 * Serves [handler] over HTTP/1.1, until the scope ends.
 *
 * An exchange is one coroutine: it calls [handler], and then it collects the stream of the response.
 * It runs on the thread of its connection, so a handler that blocks holds up the other connections of that thread:
 * give a dispatcher in [context] for handlers that block. A [kotlinx.coroutines.CoroutineExceptionHandler] in [context]
 * is told what a handler failed with: the client is told 500.
 *
 * A client that goes away cancels its exchange. Where the scope ends, the server takes no new connection,
 * waits [grace] for the exchanges it is in, and cancels the ones that are left.
 *
 * With [tls] the server speaks only `https`, as the [Certificate] says it is, and the origins of its requests say so.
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
 * Never ended by either: a handler that is slow, a response that is quiet, as a stream of events is, and a client that is
 * slow but goes on. So a client that sends a body, or reads a response, a few bytes at a time holds its connection for as long as it likes:
 * a limit for that is one of a proxy. How long a handler may take is `withTimeout` in it.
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
 * @param bootstrap options of the sockets, or an event loop group or a channel of your own. A channel of another transport needs the
 *   group of that transport. A group that is given is not shut down with the server: that is for who made it.
 *   `AUTO_READ` and the `childHandler` are the engine's: they are set after this, over yours.
 * @param ssl the TLS of the server, after the certificate of [tls]: `{ trustManager(ca).clientAuth(ClientAuth.REQUIRE) }`. Without [tls]
 *   it is an [IllegalArgumentException], and not a server without TLS. The engine speaks HTTP/1.1 only, so do not offer `h2` with ALPN.
 * @param decoder the limits of the parser: `{ setMaxHeaderSize(32 * 1024) }`. Past them the client is told 414 or 431. It has no limit for a body.
 * @param pipeline the handlers of a connection, called when the engine has added its own: `tls`, with [tls], then `codec`, `continue`
 *   and `http`. `http` takes every message, so a handler of yours comes before it, and one that is added last sees nothing:
 *   `{ addBefore("http", "mine", Mine()) }`. It has to pass on the reads and the messages one by one, as they come:
 *   with an `HttpObjectAggregator` a request that has a body is never answered.
 * @throws IllegalArgumentException when a timeout is not more than zero, or [ssl] comes without [tls].
 */
suspend fun ResourceScope.nettyServer(
    handler: HttpHandler,
    port: Port? = null,
    host: String = "0.0.0.0",
    context: CoroutineContext = EmptyCoroutineContext,
    grace: Duration = 5.seconds,
    tls: Certificate? = null,
    headersTimeout: Duration = Duration.INFINITE,
    idleTimeout: Duration = 75.seconds,
    bootstrap: ServerBootstrap.() -> Unit = {},
    ssl: (SslContextBuilder.() -> Unit)? = null,
    decoder: HttpDecoderConfig.() -> Unit = {},
    pipeline: ChannelPipeline.() -> Unit = {},
): Server {
    require(headersTimeout.isPositive()) { "headersTimeout is $headersTimeout. It is more than zero, and Duration.INFINITE for none." }
    require(idleTimeout.isPositive()) { "idleTimeout is $idleTimeout. It is more than zero, and Duration.INFINITE for none." }
    require(ssl == null || tls != null) { "ssl configures the TLS of a server that has a certificate: give tls = Certificate(…) too." }
    // A chain or a key that Netty cannot read fails here, before anything listens.
    val secure = tls?.let { SslContextBuilder.forServer(it.chain.byteInputStream(), it.privateKey.byteInputStream()).apply { ssl?.invoke(this) }.build() }
    val parser = HttpDecoderConfig().apply(decoder)
    val listening = install({
        Listening.start(host, port?.number ?: 0, bootstrap) { exchanges, stopping ->
            if (secure != null) addLast("tls", secure.newHandler(channel().alloc()))
            addLast("codec", HttpServerCodec(parser))
            addLast("continue", HttpServerExpectContinueHandler())
            addLast("http", ServerConnection(handler, exchanges, context, stopping, if (secure != null) Scheme.Https else Scheme.Http, headersTimeout, idleTimeout))
            pipeline()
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
        for (channel in connections) channel.eventLoop().execute { channel.pipeline().get(ServerConnection::class.java)?.closeWhenIdle() }
        // Until every exchange has ended and every connection has closed. An exchange can begin during grace: the handler of
        // a request whose length is said is called when the rest of it arrives, and its connection stays open until then.
        withTimeoutOrNull(grace) {
            while (true) {
                val running = exchanges.children.toList()
                val open = connections.toList()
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
    /** What the connection speaks, for the origin of its requests. */
    private val scheme: Scheme = Scheme.Http,
    private val headersTimeout: Duration = Duration.INFINITE,
    internal val idleTimeout: Duration = Duration.INFINITE,
) : ChannelInboundHandlerAdapter() {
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
        val early = ArrayList<ByteString>()
        var body: Inbound? = null
        var dispatched = false
        var job: Job? = null

        /** The request is all here. */
        var received = false

        /** The response is all sent. */
        var answered = false

        /** The handler waits for a chunk. */
        var wanting = false

        /** Bytes of the body that were read before the handler asked for them. */
        var ahead = 0L
        var dropped = 0L

        /** A short body of which the length is said is waited for, so that the handler gets it whole. */
        val waitsForWhole: Boolean = !HttpUtil.isTransferEncodingChunked(head) && HttpUtil.getContentLength(head, -1L) in 0..WHOLE_AT_MOST
    }

    override fun handlerAdded(ctx: ChannelHandlerContext) {
        this.ctx = ctx
        val peer = (ctx.channel().remoteAddress() as? InetSocketAddress)?.let { peer -> peer.address?.hostAddress?.takeIf { Port.valid(peer.port) }?.let { Connection(it, Port(peer.port)) } }
        scope = CoroutineScope(exchanges + ctx.executor().asCoroutineDispatcher() + (peer ?: EmptyCoroutineContext) + context)
    }

    override fun channelActive(ctx: ChannelHandlerContext) {
        // Accepted as the server began to stop: it takes no request.
        if (stopping.get()) return end()
        awaitHead()
        if (idleTimeout.isFinite()) {
            moved()
            idleTimer = after(idleTimeout / 4, ::idle)
        }
        ctx.read()
        ctx.fireChannelActive()
    }

    private fun after(delay: Duration, block: () -> Unit): ScheduledFuture<*> =
        ctx.executor().schedule(block, delay.inWholeNanoseconds.coerceAtLeast(1), TimeUnit.NANOSECONDS)

    private fun moved() {
        if (idleTimeout.isFinite()) moved = System.nanoTime()
    }

    private fun awaitHead() {
        if (headersTimeout.isInfinite() || headTimer != null) return
        headTimer = after(headersTimeout) { if (!over && current == null) late() }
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
        if (over) return
        val now = System.nanoTime()
        val exchange = current
        val buffer = ctx.channel().unsafe().outboundBuffer()
        val left = buffer?.totalPendingWriteBytes() ?: 0
        val written = buffer?.currentProgress() ?: 0
        val waiting = when {
            left > 0 -> left == unwritten && written == progress
            exchange == null || !exchange.dispatched || exchange.answered -> true
            else -> exchange.wanting && !exchange.received
        }
        unwritten = left
        progress = written
        if (!waiting) moved = now
        val rest = idleTimeout - (now - moved).nanoseconds
        when {
            rest.isPositive() -> idleTimer = after(minOf(rest, idleTimeout / 4), ::idle)
            // The handler was not called for this one, so nothing of an answer is out.
            left == 0L && (exchange == null || !exchange.dispatched) -> late()
            else -> end()
        }
    }

    override fun channelRead(ctx: ChannelHandlerContext, message: Any) {
        decoded = true
        when (message) {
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
            is Chunk -> current?.let { take(it, event) }
        }
    }

    private fun begin(head: HttpRequest) {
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
        val headers = head.headers().copied()
        val hosts = head.headers().getAll(HttpHeaderNames.HOST)
        val origin = when {
            hosts.size == 1 -> originOrNull(scheme, hosts[0].trim()) ?: return refuse(HttpResponseStatus.BAD_REQUEST)
            // HTTP/1.0 had no `Host`. A request of HTTP/1.1 says which host it is for, and says it once (RFC 9112, 3.2).
            hosts.isEmpty() && !head.protocolVersion().isKeepAliveDefault -> null
            else -> return refuse(HttpResponseStatus.BAD_REQUEST)
        }
        val request = requestOrNull(method, head.uri(), headers, origin = origin) ?: return refuse(HttpResponseStatus.BAD_REQUEST)
        current = Exchange(head, request)
    }

    /** A request that this engine cannot read is not a request for the handler. */
    private fun refuse(status: HttpResponseStatus) {
        over = true
        val response = DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, Unpooled.EMPTY_BUFFER)
        response.headers().set(HttpHeaderNames.CONTENT_LENGTH, 0).set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE)
        ctx.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE)
    }

    private fun take(exchange: Exchange, chunk: Chunk) {
        val body = exchange.body
        when {
            exchange.answered -> {
                exchange.dropped += chunk.bytes.size
                if (exchange.dropped > DROPPED_AT_MOST) end() else if (chunk.last) next()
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
                    body.offer(chunk.bytes)
                }
                if (chunk.last) {
                    exchange.received = true
                    body.end()
                }
            }
        }
    }

    override fun channelReadComplete(ctx: ChannelHandlerContext) {
        moved()
        // Bytes came, no request is being read, and nothing came out of the codec: they are the beginning of a head.
        if (!decoded && current == null && !over) {
            partial = true
            awaitHead()
        }
        decoded = false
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
        exchange.early.forEach(inbound::offer)
        exchange.early.clear()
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
            val (response, headers) = try {
                val response = handler(request).also { response ->
                    // RFC 9110, 15.2: a 1xx is an interim response, and never the final one. A handler cannot answer with one.
                    check(response.status.kind != Status.Kind.Informational) { "The handler answered ${response.status.code}, which is not a final response (RFC 9110, 15.2)." }
                }
                // Netty refuses a header value that it cannot send (a space or a tab at its start, a control character, DEL)
                // with an `IllegalArgumentException`. Nothing is sent yet, so that fails as the handler did: 500, as Ktor
                // and Spring answer on Netty (issue 18).
                response to nettyHeaders(response)
            } catch (e: Throwable) {
                // A cancellation that is not the exchange's own is a failure of the handler: a timeout it set, for one.
                if (e is CancellationException) currentCoroutineContext().ensureActive()
                failure = e
                Response(Status.InternalServerError).let { it to nettyHeaders(it) }
            }
            val keep = write(exchange, response, headers)
            ctx.executor().onLoop { finished(exchange, keep) }
        } catch (e: Throwable) {
            // A response that was begun cannot be taken back. The connection ends, and that is how the client knows.
            ctx.close()
            if (e is CancellationException && !currentCoroutineContext().isActive) throw e
            if (e !is Gone && failure == null) failure = e
        }
        // To the scope: the handler in the context of the server, or the one of the thread.
        failure?.let { throw if (it is CancellationException) IllegalStateException("The handler was cancelled, and not by its exchange", it) else it }
    }

    /** The headers of [response] but those of the framing, which [write] sets. Netty checks each value as it is added. */
    private fun nettyHeaders(response: Response): DefaultHttpHeaders {
        val headers = DefaultHttpHeaders()
        response.headers.forEach { name, value -> if (!framing(name)) headers.add(name, value) }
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
        if (body is Content.Stream && !bodiless) {
            when {
                length != null -> headers.set(HttpHeaderNames.CONTENT_LENGTH, length)
                head.protocolVersion().isKeepAliveDefault -> headers.set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED)
                // HTTP/1.0 has no chunks: the body ends where the connection ends.
                else -> keep = false
            }
            keepAlive(headers, head, keep)
            // The head goes out before the first chunk: a client of events waits for it.
            channel.writeAndFlush(DefaultHttpResponse(HttpVersion.HTTP_1_1, status, headers)).sent()
            var written = 0L
            body.chunks.collect { chunk ->
                if (chunk.size > 0) {
                    written += chunk.size
                    check(length == null || written <= length) { "The stream of the response is longer than the $length bytes it said." }
                    // The next chunk is asked for when this one is on the connection: a slow client is a slow stream.
                    channel.writeAndFlush(DefaultHttpContent(chunk.asByteBuf())).sent()
                }
            }
            check(length == null || written == length) { "The stream of the response ended after $written of the $length bytes it said." }
            channel.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT).sent()
        } else {
            // To HEAD the length is the one the body would have.
            // Not in a 1xx and not in a 204, which have no body to have a length of (RFC 9110, 8.6). A 304 says the length of what it stands for.
            if (length != null && response.status.kind != Status.Kind.Informational && response.status != Status.NoContent) headers.set(HttpHeaderNames.CONTENT_LENGTH, length)
            keepAlive(headers, head, keep)
            val content = if (body is Content.Bytes && !bodiless) body.bytes.asByteBuf() else Unpooled.EMPTY_BUFFER
            channel.writeAndFlush(DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, content, headers, EmptyHttpHeaders.INSTANCE)).sent()
        }
        return keep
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

    private suspend fun io.netty.channel.ChannelFuture.sent() {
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
        exchange.body?.end(IllegalStateException("The request is gone: its response was sent."))
        when {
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

    fun closeWhenIdle() {
        if (current == null && later.isEmpty()) end()
    }

    private fun end() {
        over = true
        ctx.close()
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        over = true
        headTimer?.cancel(false)
        idleTimer?.cancel(false)
        current?.let { exchange ->
            exchange.body?.end(ConnectionFailed("The connection ended before the request did"))
            exchange.job?.cancel(CancellationException("The client is gone"))
        }
        later.clear()
        ctx.fireChannelInactive()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        ctx.close()
    }
}
