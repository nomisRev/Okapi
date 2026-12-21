package http.netty

import arrow.fx.coroutines.ResourceScope
import http.ConnectionFailed
import http.Content
import http.HttpClient
import http.Method
import http.Origin
import http.Request
import http.Response
import http.Status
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
 * A client over HTTP/1.1. Its connections are closed where the scope ends.
 *
 * A request goes to its [Request.origin]. A request without one goes to [origin], which is the usual way to use a client:
 * `nettyClient("http://localhost:8080")`. Without either the request is refused with an [IllegalArgumentException].
 * The connections of an origin are kept for its next requests.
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
 *   check of the host name. The engine speaks HTTP/1.1 only, so do not offer `h2` with ALPN.
 * @param decoder the limits of the parser: `{ setMaxHeaderSize(32 * 1024) }`. A response past them is [ConnectionFailed].
 * @param pipeline the handlers of a connection, called when the engine has added its own: `tls`, for `https`, then `codec` and `http`.
 *   `http` takes every message, so a handler of yours comes before it, and one that is added last sees nothing:
 *   `{ addBefore("http", "mine", Mine()) }`. It has to pass on the reads and the messages one by one, as they come: no `HttpObjectAggregator`.
 *   A `ReadTimeoutHandler` ends a connection that waits for its next request too, and a response that is quiet.
 * @throws IllegalArgumentException when [lingeringTimeout] is less than zero.
 */
context(resources: ResourceScope)
suspend fun nettyClient(
    origin: String? = null,
    trust: List<String> = emptyList(),
    lingeringTimeout: Duration = 30.seconds,
    bootstrap: Bootstrap.() -> Unit = {},
    ssl: SslContextBuilder.() -> Unit = {},
    decoder: HttpDecoderConfig.() -> Unit = {},
    pipeline: ChannelPipeline.() -> Unit = {},
): HttpClient {
    require(!lingeringTimeout.isNegative()) { "lingeringTimeout is $lingeringTimeout. It is zero or more, and Duration.INFINITE for no limit." }
    val default = origin?.let { Origin(it) }
    // A CA that cannot be read fails here, before any request.
    val tls = tlsContext(trust).apply(ssl).build()
    val parser = HttpDecoderConfig().apply(decoder)
    val client = resources.install({ Client(default, tls, parser, lingeringTimeout, bootstrap, pipeline) }) { client, _ -> client.close() }
    return HttpClient(client::exchange)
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
    private val pipeline: ChannelPipeline.() -> Unit,
) {
    private val bootstrap = Bootstrap().option(ChannelOption.TCP_NODELAY, true).apply(configure)

    /** `null` when the group is not the client's own. Netty refuses a second group and a second channel. */
    private val group: EventLoopGroup?

    init {
        if (bootstrap.config().channelFactory() == null) bootstrap.channel(NioSocketChannel::class.java)
        group = if (bootstrap.config().group() == null) MultiThreadIoEventLoopGroup(NioIoHandler.newFactory()).also(bootstrap::group) else null
        bootstrap.option(ChannelOption.AUTO_READ, false)
    }

    private val open = DefaultChannelGroup(GlobalEventExecutor.INSTANCE)

    /** For each origin the connections that wait for a request: the one that was used last is used first. */
    private val idle = ConcurrentHashMap<Origin, ConcurrentLinkedDeque<ClientConnection>>()

    suspend fun exchange(request: Request): Response {
        val origin = request.origin ?: default
        requireNotNull(origin) { "The request does not say where it goes, and this client was given no origin: Request(…, origin = …), or nettyClient(\"http://…\")." }
        val connection = connection(origin)
        try {
            return connection.exchange(request)
        } catch (e: Throwable) {
            connection.channel.close()
            throw if (e is IOException || e is CodecException) ConnectionFailed("The request to $origin failed: ${e.message ?: e}", e) else e
        }
    }

    private suspend fun connection(origin: Origin): ClientConnection {
        val waiting = idle.computeIfAbsent(origin) { ConcurrentLinkedDeque() }
        while (true) {
            val connection = waiting.pollFirst() ?: break
            if (connection.channel.isActive) return connection
        }
        // The handlers are kept here, not looked up in the pipeline later: Netty empties the pipeline of a channel that has
        // closed, and a server that does not believe this client closes it before this coroutine may run again.
        var handshake: SslHandler? = null
        var connection: ClientConnection? = null
        val connecting: ChannelFuture = bootstrap.clone().handler(object : ChannelInitializer<SocketChannel>() {
            override fun initChannel(channel: SocketChannel) {
                open.add(channel)
                // The host goes to the server as SNI, and the certificate is checked against it.
                if (origin.secure) handshake = tls.newHandler(channel.alloc(), origin.host, origin.port.number).also { channel.pipeline().addLast("tls", it) }
                channel.pipeline().addLast("codec", HttpClientCodec(parser, false, false))
                connection = ClientConnection(origin.authority, waiting, lingeringTimeout).also { channel.pipeline().addLast("http", it) }
                channel.pipeline().pipeline()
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
        return checkNotNull(connection) { "The channel to $origin was connected without being initialised." }
    }

    suspend fun close() {
        open.close().done()
        group?.shutdownGracefully(0, 0, TimeUnit.SECONDS)?.done()
    }
}

private class WriteFailed(cause: Throwable) : Exception(cause)

/**
 * One connection, and one exchange on it at a time. The fields are the event loop's.
 * A coroutine that sends or collects comes to them through [onLoop].
 */
private class ClientConnection(
    private val authority: String,
    private val idle: ConcurrentLinkedDeque<ClientConnection>,
    private val lingeringTimeout: Duration,
) : ChannelInboundHandlerAdapter() {
    private lateinit var ctx: ChannelHandlerContext
    val channel: Channel get() = ctx.channel()

    private var current: Exchange? = null

    private class Exchange {
        val response = CompletableDeferred<Response>()
        var head: HttpResponse? = null

        /** A response that is not the answer: `100 Continue` and the like. */
        var interim = false
        val early = ArrayList<ByteString>()
        var body: Inbound? = null
        var sent = false
        var received = false
        var wanting = false
        var reusable = true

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
                    channel.writeAndFlush(DefaultHttpRequest(HttpVersion.HTTP_1_1, method, target, headers)).wrote()
                    var written = 0L
                    body.chunks.collect { chunk ->
                        if (chunk.size > 0) {
                            written += chunk.size
                            check(length == null || written <= length) { "The stream of the request is longer than the $length bytes it said." }
                            channel.writeAndFlush(DefaultHttpContent(chunk.asByteBuf())).wrote()
                            exchange.moved = System.nanoTime()
                        }
                    }
                    check(length == null || written == length) { "The stream of the request ended after $written of the $length bytes it said." }
                    channel.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT).whenSent(exchange).wrote()
                }
                else -> {
                    val bytes = (body as? Content.Bytes)?.bytes
                    // A method that has a body says that this time it is empty.
                    if (bytes != null || request.method == Method.POST || request.method == Method.PUT || request.method == Method.PATCH || request.method == Method.QUERY) {
                        headers.set(HttpHeaderNames.CONTENT_LENGTH, bytes?.size ?: 0)
                    }
                    val content = bytes?.asByteBuf() ?: Unpooled.EMPTY_BUFFER
                    channel.writeAndFlush(DefaultFullHttpRequest(HttpVersion.HTTP_1_1, method, target, content, headers, EmptyHttpHeaders.INSTANCE)).whenSent(exchange).wrote()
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
            when (message) {
                is HttpResponse -> {
                    val failure = message.decoderResult().cause()
                    when {
                        failure != null -> fail(exchange, ConnectionFailed("The response cannot be read: ${failure.message}", failure))
                        !Status.valid(message.status().code()) ->
                            fail(exchange, ConnectionFailed("The response cannot be read: ${message.status().code()} is not a status, which is a number from 100 to 599."))
                        message.status().codeClass() == HttpStatusClass.INFORMATIONAL && message.status().code() != 101 -> exchange.interim = true
                        else -> exchange.head = message
                    }
                }
                is HttpContent -> {
                    val last = message is LastHttpContent
                    val failure = message.decoderResult().cause()
                    if (failure != null) return fail(exchange, ConnectionFailed("The response cannot be read: ${failure.message}", failure))
                    if (exchange.interim) {
                        if (last) exchange.interim = false
                        return
                    }
                    val head = exchange.head ?: return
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

    private fun response(head: HttpResponse, body: Content): Response =
        Response(Status(head.status().code()), head.headers().copied(), body)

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
        exchange.response.complete(response(head, Content.Stream(HttpUtil.getContentLength(head, -1L).takeIf { it >= 0 }, inbound.chunks)))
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
        exchange.response.complete(response(head, whole(exchange.early)))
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
        if (exchange.reusable && head != null && HttpUtil.isKeepAlive(head) && channel.isActive) {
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
        exchange.body?.end(failure)
        end()
    }

    private fun end() {
        ctx.close()
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        idle.remove(this)
        current?.let { exchange ->
            exchange.sending.cancel()
            finish(exchange)
            // The server has said it all, and closed: it does not want the rest of the request.
            if (exchange.received) return@let
            val failure = ConnectionFailed(
                if (exchange.head == null) "The connection ended before the response began" else "The connection ended before the response did",
                exchange.notSent,
            )
            exchange.response.completeExceptionally(failure)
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
