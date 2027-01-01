package http.app

import java.io.File
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

class ServerAppTest {
    @Test
    fun `invalid durations are refused before entering SuspendApp`() {
        for (drain in [Duration.INFINITE, (-1).seconds]) {
            assertFailsWith<IllegalArgumentException> { serve { error("entered") }.run(netty(), drain = drain) }
        }
        for (timeout in [Duration.ZERO, (-1).seconds]) {
            assertFailsWith<IllegalArgumentException> { serve { error("entered") }.run(netty(), timeout = timeout) }
        }
    }

    @Test
    fun `a request uses the client after SIGTERM closes the listener`() = child("finish") {
        request("slow").use { socket ->
            waitFor("entered")
            terminate()
            assertTrue(socket.getInputStream().readBytes().decodeToString().endsWith("ok"), output())
        }
        assertEquals(143, exit())
        assertEvents("entered", "called upstream", "closed listener", "stopped worker", "closed dependency", "closed client", "closed upstream")
    }

    @Test
    fun `the engine cancels a request that outlives grace`() = child("grace") {
        request("slow").use {
            waitFor("entered")
            terminate()
            assertEquals(143, exit())
        }
        assertEvents("entered", "cancelled request", "closed listener", "stopped worker", "closed dependency", "closed client", "closed upstream")
    }

    @Test
    fun `failure to bind the second port releases the first listener and client`() = child("bind") {
        assertNotEquals(0, exit())
        assertTrue("BindException" in errors.readText(), errors.readText())
        assertEvents("closed listener", "stopped worker", "closed dependency", "closed client", "closed upstream")
    }

    @Test
    fun `a finite process timeout bounds a stuck finalizer`() = child("timeout") {
        terminate()
        assertEquals(143, exit())
        assertEvents("stuck")
    }

    private fun child(mode: String, test: Child.() -> Unit) {
        val java = File(System.getProperty("java.home"), "bin/java")
        val log = File.createTempFile("server-app", ".log")
        val errors = File.createTempFile("server-app", ".err")
        val process = ProcessBuilder(java.path, "-cp", System.getProperty("java.class.path"), ServerProcess::class.java.name, mode)
            .redirectOutput(log).redirectError(errors).start()
        try {
            val child = Child(process, log, errors)
            if (mode != "bind") child.request("ping").use {
                assertTrue(it.getInputStream().bufferedReader().readLine().startsWith("HTTP/1.1 200"))
            }
            child.test()
        } finally {
            if (process.isAlive) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
            log.delete()
            errors.delete()
        }
    }

    private class Child(val process: Process, val log: File, val errors: File) {
        fun output() = log.readText() + errors.readText()

        fun waitFor(prefix: String): String {
            val start = TimeSource.Monotonic.markNow()
            while (true) {
                log.readLines().firstOrNull { it.startsWith(prefix) }?.let { return it }
                check(process.isAlive && start.elapsedNow() < 15.seconds) { output() }
                Thread.sleep(10)
            }
        }

        fun request(path: String): Socket {
            val port = waitFor("port ").substringAfter(' ').toInt()
            return Socket("127.0.0.1", port).apply {
                soTimeout = 15_000
                getOutputStream().write("GET /$path HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".encodeToByteArray())
            }
        }

        fun terminate() = process.destroy()

        fun exit(): Int {
            check(process.waitFor(15, TimeUnit.SECONDS)) { output() }
            return process.exitValue()
        }

        fun assertEvents(vararg events: String) {
            assertEquals(events.toList(), log.readLines().filterNot { it.startsWith("port ") }, output())
        }
    }
}
