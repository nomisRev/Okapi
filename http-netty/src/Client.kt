package http.netty

import arrow.fx.coroutines.ResourceScope
import http.LengthMismatch
import http.ConnectionFailed
import http.Content
import http.Headers
import http.HttpClient
import http.Method
import http.Origin
import http.Request
import http.Trailers
import http.Response
import http.Status
import http.WebSocket
import http.WebSocketClient
import http.callWaitsFor
import http.framing
import http.target
import io.netty.bootstrap.Bootstrap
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
import io.netty.channel.group.DefaultChannelGroup
import io.netty.channel.nio.NioIoHandler
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioSocketChannel
import io.netty.handler.codec.CodecException
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpHeaders
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.EmptyHttpHeaders
import io.netty.handler.codec.http.HttpClientCodec
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.HttpDecoderConfig
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpHeaderValues
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http.HttpStatusClass
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.codec.http2.Http2Error
import io.netty.handler.codec.http2.Http2FrameCodecBuilder
import io.netty.handler.codec.http2.Http2GoAwayFrame
import io.netty.handler.codec.http2.Http2StreamChannel
import io.netty.handler.codec.http2.Http2MultiplexHandler
import io.netty.handler.codec.http2.Http2ResetFrame
import io.netty.handler.codec.http2.Http2Settings
import io.netty.handler.codec.http2.Http2SettingsFrame
import io.netty.handler.codec.http2.Http2StreamChannelBootstrap
import io.netty.handler.codec.http2.Http2StreamFrameToHttpObjectCodec
import io.netty.handler.ssl.ApplicationProtocolNames
import io.netty.handler.ssl.ApplicationProtocolNegotiationHandler
import java.util.concurrent.atomic.AtomicInteger
import io.netty.util.ReferenceCountUtil
import io.netty.util.concurrent.ScheduledFuture
import io.netty.util.concurrent.GlobalEventExecutor
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import io.netty.handler.ssl.SslContext
import io.netty.handler.ssl.SslContextBuilder
import io.netty.handler.ssl.SslHandler
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.io.bytestring.ByteString

/**
 * A client over HTTP/1.1 and HTTP/2. Its connections are closed where the scope ends.
 *
 * A request goes to its [Request.origin]. A request without one goes to [origin], which is the usual way to use a client:
 * `nettyClient("http://localhost:8080")`. Without either the request is refused with an [IllegalArgumentException].
 * The connections of an origin are kept for its next requests.
 *
 * Over TLS the client offers HTTP/2 and HTTP/1.1, and the server chooses (RFC 9113, 3.2). A connection of HTTP/2 carries the requests of its
 * origin at once, each on a stream, as many as the server allows; a new one is made when they run out. A request that is cut, or a response
 * that is not read to its end, ends its stream and not the connection. Without TLS the client speaks HTTP/1.1, and HTTP/2 when it is told
 * with [h2c] that the server does.
 *
 * [HttpClient.webSocket] upgrades a connection of HTTP/1.1 or opens one HTTP/2 stream using
 * extended CONNECT (RFC 8441, 3–5). If the peer chooses HTTP/2 but does not advertise
 * extended CONNECT, the call fails with [ConnectionFailed]. Use `http2 = null` for HTTP/1.1.
 *
 * A response is handed over when its head arrives, and the request goes on while it is read. When the response is all here first:
 *
 * | The response | The rest of the request |
 * |---|---|
 * | 2xx, as a `202` to an upload that the server goes on reading | is sent, and the call returns when it is: at the latest when the server closes, or when nothing more of it was sent for [lingeringTimeout]. A block of [HttpClient.exchange] has the response at once, and the call waits after it |
 * | any other status, or `Connection: close` | is not sent |
 *
 * A request that was not all sent closes its connection, and is not a failure: the response is what the server had to say.
 * A request whose stream never ends keeps the call for as long as the server reads it: `withTimeout` ends that.
 *
 * A response of which the body is a stream holds its connection. The connection is free again when the collection of the stream ends:
 * at the end of the body it is kept for the next request, and when the collection is cancelled or fails it is closed.
 * The [HttpClient] ends the collection of every stream with the call that it was opened for, so this engine has no timer for a stream that nobody reads.
 *
 * An origin of `https` is reached over TLS. The server's certificate must be for the host of the origin, and signed by a CA
 * that the JVM trusts or by one of [trust]: certificates of CAs, PEM, that are trusted besides the JVM's.
 * A server that is not believed is [ConnectionFailed], as one that does not answer.
 *
 * Besides [lingeringTimeout] two things are limited in time, and by Netty: connecting, 30 seconds, and the TLS handshake, 10 seconds. A server
 * that never answers is waited for. How long a call may take is `withTimeout` around it, and the connection of a call that is cancelled is closed.
 *
 * Netty is configured with its own types, and has its own defaults. [bootstrap], [ssl] and [decoder] are called once, when the client
 * is made, and [pipeline] for each connection, on its thread.
 *
 * @param lingeringTimeout how long a request may stand still that the server has answered already, before the rest is given up: because the
 *   server does not read it, or because its stream has nothing to send. It is not a limit on the whole request. `Duration.ZERO` gives the rest
 *   up at once, and `Duration.INFINITE` never.
 * @param bootstrap options of the sockets, `{ option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 2_000) }`, or an event loop group or a
 *   channel of your own. A channel of another transport needs the group of that transport. A group that is given is not shut down with
 *   the client: that is for who made it. `AUTO_READ` and the `handler` are the engine's: they are set after this, over yours.
 * @param ssl what the client does over TLS, after [trust]. A certificate of the client: `{ keyManager(chain, key) }`.
 *   A `trustManager` here takes the place of [trust] and of the CAs of the JVM, and `endpointIdentificationAlgorithm(null)` ends the
 *   check of the host name. Its `applicationProtocolConfig` is what [http2] says: leave it alone.
 * @param decoder the limits of the parser: `{ setMaxHeaderSize(32 * 1024) }`. A response past them is [ConnectionFailed].
 * @param http2 the settings of HTTP/2, after those of the engine: `{ initialSettings().maxHeaderListSize(16 * 1024) }`. `null` for HTTP/1.1 only.
 *   A stream may be sent 512 KiB of a response before it is read, and not Netty's 64 KiB: that is what makes a download fast over a distance.
 * @param h2c HTTP/2 without TLS, for a server that is known to speak it: a proxy or a service mesh. Every origin of `http` is spoken to that way.
 * @param pipeline the handlers of a connection of HTTP/1.1, and of each request of HTTP/2, which has a pipeline of its own. It is called when
 *   the engine has added its own: `tls`, for `https` and HTTP/1.1, then `codec` and `http`.
 *   `http` takes every message, so a handler of yours comes before it, and one that is added last sees nothing:
 *   `{ addBefore("http", "mine", Mine()) }`. It has to pass on the reads and the messages one by one, as they come: no `HttpObjectAggregator`.
 *   A `ReadTimeoutHandler` ends a connection that waits for its next request too, and a response that is quiet.
 * @throws IllegalArgumentException when [lingeringTimeout] is less than zero, or [h2c] comes without [http2].
 */
context(resources: ResourceScope)
suspend fun nettyClient(
    origin: String? = null,
    trust: List<String> = [],
    lingeringTimeout: Duration = 30.seconds,
    bootstrap: Bootstrap.() -> Unit = {},
    ssl: SslContextBuilder.() -> Unit = {},
    decoder: HttpDecoderConfig.() -> Unit = {},
    http2: (Http2FrameCodecBuilder.() -> Unit)? = {},
    h2c: Boolean = false,
    pipeline: ChannelPipeline.() -> Unit = {},
): HttpClient {
    require(!lingeringTimeout.isNegative()) { "lingeringTimeout is $lingeringTimeout. It is zero or more, and Duration.INFINITE for no limit." }
    require(!h2c || http2 != null) { "h2c is HTTP/2 without TLS, and http2 is null: HTTP/2 is off." }
    val default = origin?.let { Origin(it) }
    // A CA that cannot be read fails here, before any request.
    val tls = tlsContext(trust).apply { if (http2 != null) applicationProtocolConfig(BOTH_VERSIONS) }.apply(ssl).build()
    val parser = HttpDecoderConfig().apply(decoder)
    val client = resources.install({ Client(default, tls, parser, lingeringTimeout, bootstrap, http2, h2c, pipeline) }) { client, _ -> client.close() }
    return HttpClient(client, default, client::exchange)
}

/** What a client of TLS trusts: the CAs of the JVM, and [trust]. The host name is checked, as `https` does (RFC 9110, 4.3.4). */
private fun tlsContext(trust: List<String>): SslContextBuilder {
    val builder = SslContextBuilder.forClient().endpointIdentificationAlgorithm("HTTPS").protocols("TLSv1.3", "TLSv1.2")
    if (trust.isEmpty()) return builder
    val system = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
        .trustManagers.filterIsInstance<X509TrustManager>().flatMap { it.acceptedIssuers.toList() }
    val given = trust.flatMap { pem ->
        val read = CertificateFactory.getInstance("X.509").generateCertificates(pem.byteInputStream())
        require(read.isNotEmpty()) { "A CA to trust is PEM: -----BEGIN CERTIFICATE-----." }
        read
    }
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
    (system + given).forEachIndexed { index, certificate -> store.setCertificateEntry("ca-$index", certificate) }
    return builder.trustManager(TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) })
}

private class Client(
    private val default: Origin?,
    private val tls: SslContext,
    private val parser: HttpDecoderConfig,
    private val lingeringTimeout: Duration,
    configure: Bootstrap.() -> Unit,
    private val http2: (Http2FrameCodecBuilder.() -> Unit)?,
    private val h2c: Boolean,
    private val pipeline: ChannelPipeline.() -> Unit,
) : WebSocketClient {
    private val bootstrap = Bootstrap().option(ChannelOption.TCP_NODELAY, true).apply(configure)

    /** `null` when the group is not the client's own. Netty refuses a second group and a second channel. */
    private val group: EventLoopGroup?

    init {
        if (bootstrap.config().channelFactory() == null) bootstrap.channel(NioSocketChannel::class.java)
        group = if (bootstrap.config().group() == null) MultiThreadIoEventLoopGroup(NioIoHandler.newFactory()).also(bootstrap::group) else null
        bootstrap.option(ChannelOption.AUTO_READ, false)
    }

    private val open = DefaultChannelGroup(GlobalEventExecutor.INSTANCE)

    /** For each origin the connections of HTTP/1.1 that wait for a request: the one that was used last is used first. */
    private val idle = ConcurrentHashMap<Origin, ConcurrentLinkedDeque<ClientConnection>>()

    /** For each origin the connections of HTTP/2, which take a request whenever they have a stream to spare. */
    private val shared = ConcurrentHashMap<Origin, ConcurrentLinkedDeque<Http2ClientConnection>>()

    override suspend fun connect(request: Request, maxMessageBytes: Int, handle: suspend WebSocket.() -> Unit) =
        connect(request, maxMessageBytes, { request.headers }) { handle() }

    override suspend fun connect(
        request: Request,
        maxMessageBytes: Int,
        prepare: suspend (Method) -> Headers,
        handle: suspend WebSocket.(Headers) -> Unit,
    ) {
        val origin = requireNotNull(request.origin) { "A WebSocket needs an origin on the request or the client" }
        val connection = connection(origin)
        val channel = connection.channel
        try {
            connection.multiplexed?.requireConnect()
            val opened = channel.openWebSocket(origin, request, maxMessageBytes, prepare)
            opened.socket.handle(opened.headers)
            opened.socket.closeNormally()
        } finally {
            // Only the stream belongs to the socket on HTTP/2.
            channel.close()
        }
    }

    suspend fun exchange(request: Request): Response {
        val origin = request.origin ?: default
        requireNotNull(origin) { "The request does not say where it goes, and this client was given no origin: Request(…, origin = …), or nettyClient(\"http://…\")." }
        var again = true
        while (true) {
            val connection = connection(origin)
            try {
                return connection.exchange(request)
            } catch (e: NotProcessed) {
                // RFC 9113, 8.7: the server did nothing with it, so it is sent once more, on another stream or connection. A stream of a body that
                // was begun cannot be sent again.
                if (!again || request.body is Content.Stream && e.begun) throw e.failure
                again = false
            } catch (e: Throwable) {
                connection.channel.close()
                // A failure of ours, or of the stream of the request, is not wrapped: only what Netty says of the network.
                throw if (e is IOException && e !is ConnectionFailed && e !is LengthMismatch || e is CodecException) ConnectionFailed("The request to $origin failed: ${e.message ?: e}", e) else e
            }
        }
    }

    private suspend fun connection(origin: Origin): ClientConnection {
        val waiting = idle.computeIfAbsent(origin) { ConcurrentLinkedDeque() }
        val multiplexed = shared.computeIfAbsent(origin) { ConcurrentLinkedDeque() }
        multiplexed.removeIf { it.gone }
        for (connection in multiplexed) if (connection.reserve()) return connection.open()
        while (true) {
            val connection = waiting.pollFirst() ?: break
            if (connection.channel.isActive) return connection
        }
        // Requests at once to an origin without a connection make one each, as OkHttp and the JDK do: the version is known after the handshake.
        // Over HTTP/2 each connection is kept, and takes the requests that come after.
        return connect(origin, waiting, multiplexed)
    }

    private suspend fun connect(origin: Origin, waiting: ConcurrentLinkedDeque<ClientConnection>, multiplexed: ConcurrentLinkedDeque<Http2ClientConnection>): ClientConnection {
        // The handlers are kept here, not looked up in the pipeline later: Netty empties the pipeline of a channel that has
        // closed, and a server that does not believe this client closes it before this coroutine may run again.
        var handshake: SslHandler? = null
        var connection: ClientConnection? = null
        var multiplexing: Http2ClientConnection? = null
        // Known when the handlers of the version are in place: after the handshake over TLS, which completes its future before that.
        val agreed = CompletableDeferred<Unit>()
        fun ChannelPipeline.http1() {
            addLast("codec", HttpClientCodec(parser, false, false))
            connection = ClientConnection(origin.authority, waiting, lingeringTimeout).also { addLast("http", it) }
            pipeline()
            agreed.complete(Unit)
        }
        fun ChannelPipeline.http2(configure: Http2FrameCodecBuilder.() -> Unit) {
            // A request that is pushed is not asked for (RFC 9113, 8.4).
            val settings = Http2Settings.defaultSettings().pushEnabled(false).maxHeaderListSize(parser.maxHeaderSize.toLong()).initialWindowSize(STREAM_WINDOW)
            addLast("http2", Http2FrameCodecBuilder.forClient().initialSettings(settings).apply(configure).build())
            addLast("streams", Http2MultiplexHandler(Refused))
            multiplexing = Http2ClientConnection(origin.authority, lingeringTimeout, pipeline).also { addLast("connection", it) }
            // The connection is read all the time: its frames are for all of its streams, and each stream holds back its own server.
            channel().config().isAutoRead = true
            agreed.complete(Unit)
        }
        val connecting: ChannelFuture = bootstrap.clone().handler(object : ChannelInitializer<SocketChannel>() {
            override fun initChannel(channel: SocketChannel) {
                open.add(channel)
                val pipeline = channel.pipeline()
                // The host goes to the server as SNI, and the certificate is checked against it.
                if (origin.secure) handshake = tls.newHandler(channel.alloc(), origin.host, origin.port.number).also { pipeline.addLast("tls", it) }
                val configure = http2
                when {
                    configure == null || !origin.secure && !h2c -> pipeline.http1()
                    !origin.secure -> pipeline.http2(configure)
                    // The version is agreed on in the handshake (RFC 7301).
                    else -> pipeline.addLast("version", object : ApplicationProtocolNegotiationHandler(ApplicationProtocolNames.HTTP_1_1) {
                        override fun configurePipeline(ctx: ChannelHandlerContext, protocol: String) {
                            if (protocol == ApplicationProtocolNames.HTTP_2) ctx.pipeline().http2(configure) else ctx.pipeline().http1()
                        }

                        // The handshake future says what failed.
                        override fun handshakeFailure(ctx: ChannelHandlerContext, cause: Throwable) {
                            ctx.close()
                        }
                    })
                }
            }
        }).connect(origin.host, origin.port.number)
        try {
            connecting.done()
        } catch (e: CancellationException) {
            connecting.addListener(ChannelFutureListener.CLOSE)
            throw e
        } catch (e: Throwable) {
            throw ConnectionFailed("Nothing answers at $origin: ${e.message ?: e}", e)
        }
        val channel = connecting.channel()
        handshake?.let { handshake ->
            try {
                handshake.handshakeFuture().done()
            } catch (e: CancellationException) {
                channel.close()
                throw e
            } catch (e: Throwable) {
                channel.close()
                throw ConnectionFailed("$origin is not believed: ${e.message ?: e}", e)
            }
        }
        try {
            agreed.await()
        } catch (e: CancellationException) {
            channel.close()
            throw e
        }
        val multiplexes = multiplexing ?: return checkNotNull(connection) { "The channel to $origin was connected without being initialised." }
        // The peer can close after negotiation but before this coroutine resumes, including when it rejects
        // the client's certificate. Reserve before sharing so another caller cannot take the first stream.
        currentCoroutineContext()[BeforeReservation]?.pause?.invoke(channel)
        if (!multiplexes.reserve()) {
            channel.close()
            throw ConnectionFailed("No stream is available on the new HTTP/2 connection to $origin")
        }
        multiplexed.addFirst(multiplexes)
        return multiplexes.open()
    }

    suspend fun close() {
        open.close().done()
        group?.shutdownGracefully(0, 0, TimeUnit.SECONDS)?.done()
    }
}

private class WriteFailed(cause: Throwable) : Exception(cause)

/** A request that the server did not process, and that may be sent again (RFC 9113, 8.7). [begun] says that its head was sent. */
private class NotProcessed(val failure: ConnectionFailed, val begun: Boolean) : Exception(failure.message, failure)

/**
 * One connection, and one exchange on it at a time. The fields are the event loop's.
 * A coroutine that sends or collects comes to them through [onLoop].
 */
private class ClientConnection(
    private val authority: String,
    /** Where it waits for its next request: `null` for a stream of HTTP/2, which has one exchange and ends with it. */
    private val idle: ConcurrentLinkedDeque<ClientConnection>?,
    private val lingeringTimeout: Duration,
    val multiplexed: Http2ClientConnection? = null,
) : ChannelInboundHandlerAdapter() {
    private val stream = idle == null

    /** The code of the server's `RST_STREAM`. */
    private var reset: Long? = null

    /** The server said `GOAWAY` with a last stream before this one: it never saw it. */
    private var goneAway = false

    private lateinit var ctx: ChannelHandlerContext
    val channel: Channel get() = ctx.channel()

    private var current: Exchange? = null

    private class Exchange {
        val response = CompletableDeferred<Response>()
        val trailers = CompletableDeferred<Headers>()
        var head: HttpResponse? = null

        /** A response that is not the answer: `100 Continue` and the like. */
        var interim = false
        val early = ArrayList<ByteString>()
        var body: Inbound? = null
        var sent = false
        var received = false
        var wanting = false
        var reusable = true

        /** The head of the request was written, on the event loop. */
        @Volatile
        var begun = false

        /** The sending of the request. It goes on after the response is handed over, for as long as the response does. */
        val sending = Job()

        @Volatile
        var notSent: Throwable? = null

        /** When a part of the request was last sent, and what the connection had still to write when [linger] last looked. */
        @Volatile
        var moved = 0L
        var unwritten = 0L
        var progress = 0L
        var lingering: ScheduledFuture<*>? = null

        /** The request was not all sent when the response was handed over. It is written before [response] is completed, and read after. */
        var goesOn = false

        /** Nothing of the exchange goes on any more. The call waits for it when the response was handed over before the request was sent. */
        val over = CompletableDeferred<Unit>()
    }

    override fun handlerAdded(ctx: ChannelHandlerContext) {
        this.ctx = ctx
    }

    // Full duplex: the request is sent while the response arrives, so that a server can answer with the stream of the request.
    // The sending is not a child of the call, which would wait for it: a block that stops reading would wait for a server
    // that waits for it to read. It ends with the response instead, and the call ends that (C2): when [answered] says so,
    // when its collection ends, when the connection does, and when the call is cancelled before the head of the response.
    suspend fun exchange(request: Request): Response {
        val exchange = Exchange()
        ctx.executor().onLoop {
            current = exchange
            ctx.read()
        }
        // In the context of the caller: the stream of the request is collected there (B4).
        CoroutineScope(currentCoroutineContext().minusKey(Job) + exchange.sending).launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                send(exchange, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The stream of the request threw, or lied about its length: the call fails with that, or the body of its response does.
                ctx.executor().onLoop {
                    if (exchange.received) exchange.over.completeExceptionally(e)
                    else if (!exchange.response.completeExceptionally(e)) exchange.body?.end(e)
                    end()
                }
            }
        }
        exchange.sending.complete()
        val response = try {
            exchange.response.await()
        } catch (e: Throwable) {
            exchange.sending.cancel()
            throw e
        }
        if (exchange.goesOn) {
            exchange.over.invokeOnCompletion { cause ->
                // The block failed, or the call was cancelled.
                if (cause is CancellationException) {
                    exchange.sending.cancel()
                    channel.close()
                }
            }
            callWaitsFor(exchange.over)
        }
        return response
    }

    /** The rest of the request is not sent, and the connection is not used again: it is in the middle of a request. */
    private fun stopSending(exchange: Exchange) {
        exchange.sending.cancel()
        exchange.sent = true
        exchange.reusable = false
    }

    private suspend fun send(exchange: Exchange, request: Request) {
        val channel = ctx.channel()
        try {
            val headers = DefaultHttpHeaders()
            request.headers.forEach { name, value -> if (!framing(name)) headers.add(name, value) }
            headers.set(HttpHeaderNames.HOST, authority)
            val method = HttpMethod.valueOf(request.method.name)
            val target = request.target()
            when (val body = request.body) {
                is Content.Stream -> {
                    val length = body.length
                    if (length != null) headers.set(HttpHeaderNames.CONTENT_LENGTH, length) else headers.set(HttpHeaderNames.TRANSFER_ENCODING, HttpHeaderValues.CHUNKED)
                    channel.writeAndFlush(DefaultHttpRequest(HttpVersion.HTTP_1_1, method, target, headers)).begins(exchange).wrote()
                    var written = 0L
                    body.chunks.collect { chunk ->
                        if (chunk.size > 0) {
                            written += chunk.size
                            if (length != null && written > length) throw LengthMismatch("request", length, written)
                            channel.writeAndFlush(DefaultHttpContent(chunk.asByteBuf())).wrote()
                            exchange.moved = System.nanoTime()
                        }
                    }
                    if (length != null && written != length) throw LengthMismatch("request", length, written)
                    channel.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT).whenSent(exchange).wrote()
                }
                else -> {
                    val bytes = (body as? Content.Bytes)?.bytes
                    // A method that has a body says that this time it is empty.
                    if (bytes != null || request.method == Method.POST || request.method == Method.PUT || request.method == Method.PATCH || request.method == Method.QUERY) {
                        headers.set(HttpHeaderNames.CONTENT_LENGTH, bytes?.size ?: 0)
                    }
                    val content = bytes?.asByteBuf() ?: Unpooled.EMPTY_BUFFER
                    channel.writeAndFlush(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, method, target, content, headers, EmptyHttpHeaders.INSTANCE)).begins(exchange).whenSent(exchange).wrote()
                }
            }
        } catch (e: WriteFailed) {
            // The server may have answered and closed. Then its response says what happened, and without one the end of the connection does.
            exchange.notSent = e.cause
            ctx.executor().onLoop { exchange.reusable = false }
        }
        ctx.executor().onLoop {
            exchange.sent = true
            release(exchange)
        }
    }

    /**
     * The request is all sent when its last write is, on the event loop: not when the coroutine that sent it resumes.
     * A caller that has its response may ask again before that coroutine runs, and finds the connection free.
     */
    private fun ChannelFuture.whenSent(exchange: Exchange): ChannelFuture = addListener { written ->
        if (written.isSuccess) {
            exchange.sent = true
            release(exchange)
        }
    }

    private fun ChannelFuture.begins(exchange: Exchange): ChannelFuture = addListener { if (it.isSuccess) exchange.begun = true }

    private suspend fun ChannelFuture.wrote() {
        try {
            done()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw WriteFailed(e)
        }
    }

    override fun channelRead(ctx: ChannelHandlerContext, message: Any) {
        try {
            // A server that speaks without being asked is not one to go on with.
            val exchange = current ?: return end()
            if (exchange.received) return giveUp(exchange)
            // A head and its body can be one message: a response of HTTP/2 that has no body, or is a 1xx.
            if (message is HttpResponse) {
                val failure = message.decoderResult().cause()
                when {
                    failure != null -> return fail(exchange, ConnectionFailed("The response cannot be read: ${failure.message}", failure))
                    !Status.valid(message.status().code()) ->
                        return fail(exchange, ConnectionFailed("The response cannot be read: ${message.status().code()} is not a status, which is a number from 100 to 599."))
                    message.status().codeClass() == HttpStatusClass.INFORMATIONAL && message.status().code() != 101 -> exchange.interim = true
                    else -> exchange.head = message
                }
            }
            when (message) {
                is HttpContent -> {
                    val last = message is LastHttpContent
                    val failure = message.decoderResult().cause()
                    if (failure != null) return fail(exchange, ConnectionFailed("The response cannot be read: ${failure.message}", failure))
                    if (exchange.interim) {
                        if (last) exchange.interim = false
                        return
                    }
                    val head = exchange.head ?: return
                    // RFC 9110, 6.5: trailing fields are separate from the initial headers.
                    if (message is LastHttpContent) exchange.trailers.complete(message.trailingHeaders().copied())
                    val bytes = message.content().toByteString()
                    val body = exchange.body
                    if (body == null) {
                        if (bytes.size > 0) exchange.early += bytes
                        if (last) {
                            answered(exchange, head)
                        }
                    } else {
                        if (bytes.size > 0) {
                            exchange.wanting = false
                            body.offer(bytes)
                        }
                        if (last) {
                            answered(exchange, head)
                        }
                    }
                }
            }
        } finally {
            ReferenceCountUtil.release(message)
        }
    }

    private fun response(exchange: Exchange, head: HttpResponse, body: Content): Response =
        Response(Status(head.status().code()), head.headers().copied(), body, trailers = Trailers.received(
            head.headers().getAll(HttpHeaderNames.TRAILER).flatMap { it.split(',').map(String::trim) },
        ) { exchange.trailers.await() })

    override fun channelReadComplete(ctx: ChannelHandlerContext) {
        val exchange = current
        if (exchange != null) {
            val head = exchange.head
            // A short body of which the length is said is waited for. Any other body that is not all here is handed over as a stream.
            val waitsForWhole = head != null && !HttpUtil.isTransferEncodingChunked(head) && HttpUtil.getContentLength(head, -1L) in 0..WHOLE_AT_MOST
            if (head != null && exchange.body == null && !exchange.received && !waitsForWhole) stream(exchange, head)
            // One that is all here is read on while the request is sent: that is how a server that closes is seen.
            if (exchange.received || exchange.body == null || exchange.wanting) ctx.read()
        } else if (channel.isActive) {
            ctx.read()
        }
        ctx.fireChannelReadComplete()
    }

    private fun stream(exchange: Exchange, head: HttpResponse) {
        val inbound = Inbound(
            ctx.executor(),
            more = {
                if (current === exchange && !exchange.received) {
                    exchange.wanting = true
                    ctx.read()
                }
            },
            // A collection that ends before the body does leaves a connection that is in the middle of a response.
            ended = { complete ->
                if (!complete) {
                    exchange.sending.cancel()
                    ctx.executor().onLoop { if (current === exchange) end() }
                }
            },
        )
        exchange.early.forEach(inbound::offer)
        exchange.early.clear()
        exchange.body = inbound
        // A server that answers before it has the request and closes the connection does not want the rest (RFC 9112, 9.5).
        if (!exchange.sent && !HttpUtil.isKeepAlive(head)) stopSending(exchange)
        exchange.goesOn = !exchange.sent
        exchange.response.complete(response(exchange, head, Content.Stream(HttpUtil.getContentLength(head, -1L).takeIf { it >= 0 }, inbound.chunks)))
    }

    /**
     * The response is all here. A server that took the request may read on, and gets the rest: it says so by closing when it does not want
     * that (RFC 9112, 9.5). After another status than 2xx nobody waits for the rest.
     */
    private fun answered(exchange: Exchange, head: HttpResponse) {
        exchange.received = true
        when {
            exchange.sent -> release(exchange)
            head.status().codeClass() != HttpStatusClass.SUCCESS || !HttpUtil.isKeepAlive(head) || lingeringTimeout == Duration.ZERO -> giveUp(exchange)
            lingeringTimeout.isFinite() -> {
                exchange.moved = System.nanoTime()
                linger(exchange)
            }
        }
        val body = exchange.body
        if (body != null) return body.end()
        exchange.goesOn = !exchange.sent
        exchange.response.complete(response(exchange, head, whole(exchange.early)))
    }

    /** Looks four times in each [lingeringTimeout] whether the request moves: one large write is sent for longer than that. */
    private fun linger(exchange: Exchange) {
        if (current !== exchange) return
        val now = System.nanoTime()
        val buffer = channel.unsafe().outboundBuffer()
        val left = buffer?.totalPendingWriteBytes() ?: 0
        val written = buffer?.currentProgress() ?: 0
        if (left != exchange.unwritten || written != exchange.progress) exchange.moved = now
        exchange.unwritten = left
        exchange.progress = written
        val rest = lingeringTimeout - (now - exchange.moved).nanoseconds
        if (!rest.isPositive()) return giveUp(exchange)
        exchange.lingering = ctx.executor().schedule({ linger(exchange) }, minOf(rest, lingeringTimeout / 4).inWholeNanoseconds.coerceAtLeast(1), TimeUnit.NANOSECONDS)
    }

    private fun giveUp(exchange: Exchange) {
        if (!exchange.sent) stopSending(exchange)
        release(exchange)
    }

    /** The connection is free when the request is all sent and the response is all here. */
    private fun release(exchange: Exchange) {
        if (current !== exchange || !exchange.received || !exchange.sent) return
        current = null
        val head = exchange.head
        val idle = idle
        if (idle != null && exchange.reusable && head != null && HttpUtil.isKeepAlive(head) && channel.isActive) {
            idle.addFirst(this)
            // It is read while it waits: that is how a server that closes it is seen.
            ctx.read()
        } else {
            end()
        }
        finish(exchange)
    }

    private fun finish(exchange: Exchange) {
        exchange.lingering?.cancel(false)
        exchange.over.complete(Unit)
    }

    private fun fail(exchange: Exchange, failure: ConnectionFailed) {
        exchange.response.completeExceptionally(failure)
        exchange.trailers.completeExceptionally(failure)
        exchange.body?.end(failure)
        end()
    }

    private fun end() {
        ctx.close()
    }

    /**
     * The server ended the stream. After a whole response that is how it says that it does not want the rest of the request (RFC 9113, 8.1).
     * Netty closes the stream after this, and the close says what failed.
     */
    override fun userEventTriggered(ctx: ChannelHandlerContext, event: Any) {
        if (event is Http2ResetFrame) {
            reset = event.errorCode()
            current?.let { if (it.received) giveUp(it) else stopSending(it) }
        }
        // Netty tells only the streams after the last one that the server took.
        if (event is Http2GoAwayFrame) goneAway = true
        ctx.fireUserEventTriggered(event)
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        idle?.remove(this)
        current?.let { exchange ->
            exchange.sending.cancel()
            finish(exchange)
            // The server has said it all, and closed: it does not want the rest of the request.
            if (exchange.received) return@let
            val ended = if (stream) "The stream ended" + (reset?.let { " with ${Http2Error.valueOf(it) ?: it}" } ?: "") else "The connection ended"
            val failure = ConnectionFailed(
                if (exchange.head == null) "$ended before the response began" else "$ended before the response did",
                exchange.notSent,
            )
            // Nothing of a response came, and the server says that it did nothing with the request, or never had its head (RFC 9113, 8.7).
            val unprocessed = stream && exchange.head == null && (reset == Http2Error.REFUSED_STREAM.code() || goneAway || !exchange.begun)
            exchange.response.completeExceptionally(if (unprocessed) NotProcessed(failure, exchange.begun) else failure)
            exchange.trailers.completeExceptionally(failure)
            exchange.body?.end(failure)
        }
        current = null
        ctx.fireChannelInactive()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        current?.let { if (it.notSent == null) it.notSent = cause }
        ctx.close()
    }
}

/** A connection of HTTP/2, whose requests are its streams. Its server says how many of them it takes at once. */
private class Http2ClientConnection(
    private val authority: String,
    private val lingeringTimeout: Duration,
    private val pipeline: ChannelPipeline.() -> Unit,
) : ChannelInboundHandlerAdapter() {
    private lateinit var ctx: ChannelHandlerContext
    private val streams = AtomicInteger()
    private val firstSettings = CompletableDeferred<Unit>()
    @Volatile private var extended = false

    // RFC 8441, 3. Never send :protocol until the peer has explicitly opted in.
    suspend fun requireConnect() {
        firstSettings.await()
        if (!extended) throw ConnectionFailed("$authority did not enable extended CONNECT")
    }

    /** Until the server says, 100: RFC 9113, 6.5.2, asks a server to allow no fewer. */
    @Volatile
    private var limit = 100

    /** The server said `GOAWAY`, or the connection ended: it takes no other request. */
    @Volatile
    var gone = false
        private set

    override fun handlerAdded(ctx: ChannelHandlerContext) {
        this.ctx = ctx
    }

    /** Takes a stream, when one is to spare. */
    fun reserve(): Boolean {
        while (true) {
            if (gone || !ctx.channel().isActive) return false
            val taken = streams.get()
            if (taken >= limit) return false
            if (streams.compareAndSet(taken, taken + 1)) return true
        }
    }

    /** Opens the stream that [reserve] took. */
    suspend fun open(): ClientConnection {
        var connection: ClientConnection? = null
        val opening = Http2StreamChannelBootstrap(ctx.channel()).handler(object : ChannelInitializer<Channel>() {
            override fun initChannel(channel: Channel) {
                // A stream is read when someone waits for what it brings, as a connection of HTTP/1.1 is.
                channel.config().isAutoRead = false
                channel.closeFuture().addListener { streams.decrementAndGet() }
                channel.pipeline().addLast("codec", Http2StreamFrameToHttpObjectCodec(false))
                connection = ClientConnection(authority, null, lingeringTimeout, this@Http2ClientConnection).also { channel.pipeline().addLast("http", it) }
                channel.pipeline().pipeline()
            }
        }).open()
        try {
            opening.done()
        } catch (e: CancellationException) {
            opening.addListener { if (it.isSuccess) opening.now.close() else streams.decrementAndGet() }
            throw e
        } catch (e: Throwable) {
            if (connection == null) streams.decrementAndGet()
            throw ConnectionFailed("No stream could be opened to $authority: ${e.message ?: e}", e)
        }
        return checkNotNull(connection) { "The stream to $authority was opened without being initialised." }
    }

    /** What Netty tells of the connection, which it has answered: its settings, a GOAWAY, pings. */
    override fun channelRead(ctx: ChannelHandlerContext, message: Any) {
        when (message) {
            is Http2SettingsFrame -> {
                val settings = message.settings()
                settings.maxConcurrentStreams()?.let { limit = it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }
                if (settings.connectProtocolEnabled() == true) extended = true
                firstSettings.complete(Unit)
            }
            // The streams that it took go on; the server answers them.
            is Http2GoAwayFrame -> gone = true
        }
        ReferenceCountUtil.release(message)
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        gone = true
        if (!firstSettings.isCompleted)
            firstSettings.completeExceptionally(ConnectionFailed("$authority closed before sending its settings"))
        ctx.fireChannelInactive()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        ctx.close()
    }
}

/** A stream that the server opens: a push, which [Http2Settings.pushEnabled] said not to send. */
private object Refused : ChannelInboundHandlerAdapter() {
    override fun isSharable() = true

    override fun channelActive(ctx: ChannelHandlerContext) {
        ctx.close()
    }
}
