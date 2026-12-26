package http.netty

import http.ConnectionFailed
import http.Headers
import http.Method
import http.Origin
import http.Request
import http.Status
import http.WebSocketRefused
import http.framing
import http.target
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.DefaultHttpHeaders
import io.netty.handler.codec.http.EmptyHttpHeaders
import io.netty.handler.codec.http.FullHttpResponse
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http.websocketx.Utf8FrameValidator
import io.netty.handler.codec.http.websocketx.WebSocketClientHandshaker13
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator
import io.netty.handler.codec.http.websocketx.WebSocketVersion
import io.netty.handler.codec.http2.DefaultHttp2Headers
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame
import io.netty.handler.codec.http2.Http2StreamChannel
import io.netty.handler.codec.http2.HttpConversionUtil
import java.net.URI
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred

internal class OpenedWebSocket(val socket: NettySocket, val headers: Headers)

/** The connection (a child channel on HTTP/2) is reserved for the duration of this call. */
internal suspend fun Channel.openWebSocket(
    origin: Origin,
    request: Request,
    limit: Int,
    prepare: suspend (Method) -> Headers,
): OpenedWebSocket {
    // RFC 9449, 4.2 and RFC 8441, 5. Prepare in the caller's coroutine once the wire method is known.
    val method = if (this is Http2StreamChannel) Method.CONNECT else Method.GET
    val headers = DefaultHttpHeaders()
    prepare(method).forEach { name, value -> if (!framing(name)) headers.add(name, value) }
    // This engine offers no extensions or subprotocols (RFC 6455, 4.1).
    headers.remove("Sec-WebSocket-Extensions").remove("Sec-WebSocket-Protocol")
    val target = request.target()
    val scheme = if (origin.secure) "wss" else "ws"
    val upgrade = if (method == Method.CONNECT) null else WebSocketClientHandshaker13(
        URI("$scheme://${origin.authority}$target"), WebSocketVersion.V13, null, false, headers, limit,
    )
    val handshake = ClientHandshake(upgrade, limit)
    try {
        eventLoop().submit(Runnable {
            if (!isActive) throw ConnectionFailed("The connection to $origin has closed")
            pipeline().replace("http", "handshake", handshake)
        }).done()
        if (upgrade == null) {
            // RFC 8441, 4–5. Keep the stream open and omit the HTTP/1-specific handshake fields.
            val fields = DefaultHttp2Headers().method(method.name).authority(origin.authority)
                .scheme(origin.scheme.toString()).path(target).set(":protocol", "websocket")
            HttpConversionUtil.toHttp2Headers(headers, fields)
            fields.remove("sec-websocket-key")
            fields.set("sec-websocket-version", "13")
            writeAndFlush(DefaultHttp2HeadersFrame(fields, false)).done()
        } else {
            // RFC 6455, 4.1. Netty supplies the nonce and verifies the server's reply.
            upgrade.handshake(this).done()
        }
        read()
        return handshake.opened.await()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (refused: WebSocketRefused) {
        throw refused
    } catch (cause: Exception) {
        throw ConnectionFailed("WebSocket handshake with $origin failed: ${cause.message}", cause)
    }
}

private class ClientHandshake(
    private val upgrade: WebSocketClientHandshaker13?,
    private val limit: Int,
) : SimpleChannelInboundHandler<HttpResponse>() {
    val opened = CompletableDeferred<OpenedWebSocket>()

    override fun channelRead0(ctx: ChannelHandlerContext, response: HttpResponse) {
        response.decoderResult().cause()?.let { throw it }
        val status = response.status().code()
        if (status in 100..199 && status != 101) return
        val headers = response.headers()
        // The HTTP/2 conversion inserts fields for the HTTP/1 codec. They did not come from the peer.
        val fields = if (upgrade == null) headers.copied { it != "x-http2-stream-id" && it != "transfer-encoding" } else headers.copied()
        // RFC 6455, 4.1 and RFC 8441, 5. A refusal has an ordinary HTTP head. Never wait for its body.
        val accepted = if (upgrade != null) status == 101 else status in 200..299
        if (!accepted) {
            opened.completeExceptionally(WebSocketRefused(Status(status), fields))
            ctx.close()
            return
        }
        // RFC 6455, 4.1. Reject a selection the client did not offer on either transport.
        if (headers.contains("Sec-WebSocket-Extensions") || headers.contains("Sec-WebSocket-Protocol"))
            throw ConnectionFailed("The server selected an unoffered WebSocket extension or subprotocol")
        val channel = ctx.channel()
        if (upgrade != null) {
            // A 101 has no content (RFC 9110, 6.4.1).
            val head = DefaultFullHttpResponse(
                response.protocolVersion(), response.status(), Unpooled.EMPTY_BUFFER, headers, EmptyHttpHeaders.INSTANCE,
            )
            upgrade.finishHandshake(channel, head)
        } else if (response is FullHttpResponse) {
            throw ConnectionFailed("The server ended extended CONNECT before opening the WebSocket")
        }
        val socket = NettySocket(channel, client = true)
        ctx.pipeline().addBefore(ctx.name(), "utf8", Utf8FrameValidator())
        ctx.pipeline().addBefore(ctx.name(), "messages", WebSocketFrameAggregator(limit))
        if (upgrade == null) channel.webSocketFrames(limit, socket, client = true)
        ctx.pipeline().replace(this, "websocket", socket)
        opened.complete(OpenedWebSocket(socket, fields))
    }

    override fun channelReadComplete(ctx: ChannelHandlerContext) {
        ctx.read()
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        opened.completeExceptionally(ConnectionFailed("The server closed during the WebSocket handshake"))
        ctx.fireChannelInactive()
    }

    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        opened.completeExceptionally(cause)
        ctx.close()
    }
}
