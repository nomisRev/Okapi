package http.netty

import arrow.fx.coroutines.resourceScope
import http.Content
import http.Response
import http.Status
import io.netty.util.internal.logging.InternalLoggerFactory
import io.netty.util.internal.logging.JdkLoggerFactory
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation

/** A server in a process of its own, which can run out of file descriptors. */
internal object FewDescriptors {
    @JvmStatic
    fun main(args: Array<String>) = kotlinx.coroutines.runBlocking<Unit> {
        // What an application without SLF4J gets. It is on the classpath of the tests.
        InternalLoggerFactory.setDefaultFactory(JdkLoggerFactory.INSTANCE)
        resourceScope {
            val server = nettyServer({ Response(Status.Ok, body = Content("here")) }, host = "127.0.0.1")
            println("port ${server.port}")
            awaitCancellation()
        }
    }
}

class DescriptorsTest {
    private fun connect(port: Int): Socket? {
        val socket = Socket()
        return try {
            socket.apply { connect(InetSocketAddress("127.0.0.1", port), 500) }
        } catch (_: IOException) {
            socket.close()
            null
        }
    }

    private fun answers(port: Int): Boolean = try {
        connect(port)?.use { socket ->
            socket.soTimeout = 1_000
            socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: a\r\nConnection: close\r\n\r\n".toByteArray())
            socket.getInputStream().readBytes().decodeToString().endsWith("here")
        } ?: false
    } catch (_: IOException) {
        false
    }

    @Test
    fun `a server that ran out of descriptors accepts again when it has some`() {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val log = File.createTempFile("descriptors", ".log")
        val process = ProcessBuilder("sh", "-c", "ulimit -n 512; exec \"\$0\" \"\$@\"", java, "-cp", System.getProperty("java.class.path"), FewDescriptors::class.java.name)
            .redirectError(log).start()
        val held = ArrayList<Socket>()
        try {
            val port = generateSequence { process.inputStream.bufferedReader().readLine() }.first { it.startsWith("port ") }.removePrefix("port ").toInt()
            // The queue of the system can be full before the server is: a connection that is refused is tried again.
            val until = System.nanoTime() + 20_000_000_000
            while ("Too many open files" !in log.readText()) {
                assertTrue(System.nanoTime() < until, "${held.size} connections were not too many: ${log.readText().take(3000)}")
                connect(port)?.let(held::add) ?: Thread.sleep(20)
            }
            held.forEach(Socket::close)
            val recoveryDeadline: Long = System.nanoTime() + 20_000_000_000
            while (!answers(port)) {
                assertTrue(System.nanoTime() < recoveryDeadline, "the server does not answer any more")
                Thread.sleep(500) // Retry pacing only: a successful response is the recovery observation.
            }
        } finally {
            held.forEach(Socket::close)
            process.destroyForcibly().waitFor()
            log.delete()
        }
    }
}
