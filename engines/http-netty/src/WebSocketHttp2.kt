package http.netty

import io.netty.buffer.ByteBuf
import io.netty.channel.Channel
import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelPromise
import io.netty.handler.codec.http.DefaultFullHttpRequest
import io.netty.handler.codec.http.DefaultHttpContent
import io.netty.handler.codec.http.DefaultHttpResponse
import io.netty.handler.codec.http.HttpContent
import io.netty.handler.codec.http.HttpHeaders
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.LastHttpContent
import io.netty.handler.codec.http.websocketx.WebSocket13FrameDecoder
import io.netty.handler.codec.http.websocketx.WebSocket13FrameEncoder
import io.netty.handler.codec.http2.Http2Error
import io.netty.handler.codec.http2.Http2Exception
import io.netty.handler.codec.http2.Http2HeadersFrame
import io.netty.handler.codec.http2.Http2ResetFrame
import io.netty.handler.codec.http2.Http2StreamFrame
import io.netty.handler.codec.http2.Http2StreamFrameToHttpObjectCodec
import io.netty.handler.codec.http2.HttpConversionUtil

// Netty translates CONNECT to the authority form. The target of an extended CONNECT is
// the path instead (RFC 8441, 4). Only a real pseudo-header can select this handshake.
internal class WebSocketConnect(path: String) : DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.CONNECT, path)

internal class ServerStreamCodec(private val extended: Boolean) : Http2StreamFrameToHttpObjectCodec(true) {
    override fun decode(ctx: ChannelHandlerContext, frame: Http2StreamFrame, out: MutableList<Any>) {
        if (frame !is Http2HeadersFrame) return super.decode(ctx, frame, out)
        val fields = frame.headers()
        val protocol = fields[":protocol"] ?: return super.decode(ctx, frame, out)
        val id = frame.stream().id()
        val path = fields.path()?.toString()
        if (!extended || fields.method()?.toString() != "CONNECT" || fields.authority().isNullOrEmpty() ||
            fields.scheme()?.toString() !in listOf("http", "https") || path == null || !path.startsWith('/') ||
            fields.contains("connection") || fields.contains("upgrade") || frame.isEndStream) {
            throw Http2Exception.streamError(id, Http2Error.PROTOCOL_ERROR, "Invalid extended CONNECT")
        }
        if (protocol.toString() != "websocket")
            throw Http2Exception.streamError(id, Http2Error.PROTOCOL_ERROR, "Unsupported CONNECT protocol")
        val request = WebSocketConnect(path)
        try {
            HttpConversionUtil.addHttp2ToHttpHeaders(id, fields, request, false)
            request.headers().remove("x-http2-protocol").remove("x-http2-path")
            out.add(request)
        } catch (failure: Throwable) {
            request.release()
            throw failure
        }
    }
}

// RFC 8441, 5. A 200 opens this stream. DATA boundaries are independent of frame boundaries.
// Keep the HTTP/2 codec to handle flow control and the transition to END_STREAM.
internal suspend fun Channel.acceptWebSocket(headers: HttpHeaders, limit: Int, socket: NettySocket) {
    webSocketFrames(limit, socket, client = false)
    writeAndFlush(DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, headers)).done()
}

// Client-to-server frames are masked even on HTTP/2 (RFC 8441, 5 and RFC 6455, 5.3).
internal fun Channel.webSocketFrames(limit: Int, socket: NettySocket, client: Boolean) {
    pipeline().addBefore("utf8", "data", SocketData(socket))
    pipeline().addBefore("utf8", "wsdecoder", WebSocket13FrameDecoder(!client, false, limit))
    pipeline().addBefore("utf8", "wsencoder", WebSocket13FrameEncoder(client))
}

internal fun Channel.endWebSocketStream() {
    writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT)
    read()
}

private class SocketData(private val socket: NettySocket) : ChannelDuplexHandler() {
    override fun channelRead(ctx: ChannelHandlerContext, msg: Any) {
        if (msg !is HttpContent) {
            io.netty.util.ReferenceCountUtil.release(msg)
            ctx.close()
            return
        }
        try {
            if (msg.content().isReadable) ctx.fireChannelRead(msg.content().retain())
            // A close and END_STREAM can arrive together. Let the reply and its END_STREAM
            // finish before Netty releases the child channel, or the peer would get a reset.
            if (msg is LastHttpContent && !socket.isClosing) ctx.close()
        } finally {
            msg.release()
        }
    }

    override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
        ctx.write(if (msg is ByteBuf) DefaultHttpContent(msg) else msg, promise)
    }

    override fun userEventTriggered(ctx: ChannelHandlerContext, event: Any) {
        ctx.fireUserEventTriggered(event)
        if (event is Http2ResetFrame) ctx.executor().execute { ctx.close() }
    }
}
