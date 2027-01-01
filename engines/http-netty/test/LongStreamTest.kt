package http.netty

import arrow.fx.coroutines.resourceScope
import http.Port
import http.connection
import http.engine.StreamTransfer
import http.engine.TestCertificates
import io.netty.handler.codec.http2.Http2StreamChannel
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Like uring-bench's LongChecks. STREAM_GIB=5 takes every counter past 32 bits. */
class LongStreamTest {
    @Test fun `four streamed bodies use one connection with and without a declared length`() = runBlocking {
        val size = System.getenv("STREAM_GIB")?.let {
            val gib = it.toLong()
            require(gib > 0 && gib <= Long.MAX_VALUE shr 30)
            gib shl 30
        } ?: (1024L * 1024 + 13)
        val transfer = StreamTransfer(size, checkLengths = true)
        for (protocol in ["http", "https", "h2"]) withTimeout(10.minutes) {
            val ports = ConcurrentLinkedQueue<Port>()
            val multiplexed = ConcurrentLinkedQueue<Boolean>()
            val secure = protocol != "http"
            resourceScope {
                val server = nettyServer({
                    ports.add(checkNotNull(connection()).port)
                    transfer.handler(it)
                }, host = "127.0.0.1", tls = if (secure) TestCertificates.localhost else null,
                    http2 = if (protocol == "h2") ({}) else null) {
                    multiplexed.add(channel() is Http2StreamChannel)
                }
                val scheme = if (secure) "https" else "http"
                transfer.exchange(nettyClient("$scheme://127.0.0.1:${server.port}", trust = [TestCertificates.authority]))
            }
            assertEquals(4, ports.size, protocol)
            assertEquals(1, ports.distinct().size, "$protocol: $ports")
            assertEquals([protocol == "h2"], multiplexed.distinct(), protocol)
            println("$protocol: four bodies of $size bytes on one connection")
        }
    }
}
