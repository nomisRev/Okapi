package interop

import arrow.fx.coroutines.resourceScope
import http.*
import http.netty.nettyServer
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelOutboundHandlerAdapter
import io.netty.channel.ChannelPromise
import io.netty.handler.codec.http.HttpResponse
import io.netty.handler.codec.http2.Http2StreamChannel
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

private val stop = CompletableDeferred<Unit>()
private val waiting = AtomicInteger()

// uring-bench's numbered lines. Verify every byte even when the proxy rechunks them.
private fun large() = Content(flow {
    val lines = ByteArray(4096 * 9)
    for (first in 0 until (1 shl 19) step 4096) {
        repeat(4096) { i ->
            var n = first + i
            for (d in 7 downTo 0) {
                lines[i * 9 + d] = ('0'.code + n % 10).toByte()
                n /= 10
            }
            lines[i * 9 + 8] = 10
        }
        emit(ByteString(lines))
    }
}, 9L shl 19)

private fun ok(text: String) = Response(Status.Ok, body = Content(text))

private val serve: HttpHandler = { request ->
    when (request.path) {
        emptyList<String>(), ["echo"] -> {
            // h1spec expects an echo at / for every method. Drain the upload even on 413.
            val data = java.io.ByteArrayOutputStream()
            var tooLarge = false
            request.body.chunks().collect { chunk ->
                if (chunk.size > (1 shl 20) - data.size()) tooLarge = true
                if (!tooLarge) data.write(chunk.toByteArray())
            }
            if (tooLarge) Response(Status.ContentTooLarge)
            else Response(Status.Ok, body = Content(ByteString(data.toByteArray())))
        }
        ["plaintext"] -> ok("Hello, World!")
        ["sleep"] -> { delay(20); ok("slept") }
        ["stream"] -> Response(Status.Ok, body = Content(flow {
            repeat(3) { emit("part\n".encodeToByteString()); delay(10) }
        }))
        ["large"] -> Response(Status.Ok, body = large())
        ["slow"] -> {
            println("waiting ${waiting.incrementAndGet()}")
            stop.await()
            delay(250)
            ok("slow")
        }
        else -> Response(Status.NotFound)
    }
}

// Measure the origin leg independently of the client's connection to the proxy.
private class Protocol(private val name: String) : ChannelOutboundHandlerAdapter() {
    override fun write(ctx: ChannelHandlerContext, msg: Any, promise: ChannelPromise) {
        if (msg is HttpResponse) msg.headers().set("X-Origin-Protocol", name)
        ctx.write(msg, promise)
    }
}

private suspend fun listen(port: Int, tls: Certificate?) = resourceScope {
    nettyServer(serve, port = Port(port), tls = tls, h2c = tls == null,
        idleTimeout = 2.seconds, grace = 10.seconds) {
        val h2 = channel() is Http2StreamChannel
        val protocol = if (tls == null) (if (h2) "h2c" else "http") else (if (h2) "h2" else "https")
        addBefore("http", "protocol", Protocol(protocol))
    }
    println("listening $port")
    stop.await()
}

fun main() = runBlocking {
    val closed = CompletableDeferred<Unit>()
    Runtime.getRuntime().addShutdownHook(Thread {
        stop.complete(Unit)
        runBlocking { closed.await() }
    })
    try {
        coroutineScope {
            launch { listen(8080, null) }
            if (File("/tls/cert.pem").exists()) launch {
                listen(8443, Certificate(File("/tls/cert.pem").readText(), File("/tls/key.pem").readText()))
            }
        }
    } finally {
        closed.complete(Unit)
    }
}
