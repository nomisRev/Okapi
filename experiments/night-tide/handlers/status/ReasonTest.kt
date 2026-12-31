package tickets

import arrow.fx.coroutines.resourceScope
import http.*
import http.netty.nettyServer
import java.net.Socket
import kotlinx.coroutines.runBlocking
import kotlin.test.*

@OptIn(CustomStatusCode::class)
private object QuotaLimited : Status(460, "Quota Exceeded")

class ReasonTest {
    @Test
    fun `a custom reason is separate from numeric identity`() {
        assertEquals("Quota Exceeded", QuotaLimited.reason)
        assertEquals<Status>(QuotaLimited, Status(460))
        assertEquals("460", QuotaLimited.toString())
        assertNull(Status(460).reason)
        assertEquals("Account absent", Status(404, "Account absent").reason)
        assertEquals("Not Found", Status.NotFound.reason)
        assertEquals(Status.NotFound.hashCode(), Status(404, "").hashCode())
        assertEquals("x\ty", Status(460, "x\ty").reason)
        for (invalid in listOf("x\ny", "x\ry", "x\u0000", "x\u007f", "☃")) {
            assertFailsWith<IllegalArgumentException> { Status(460, invalid) }
        }
    }

    @Test
    fun `the HTTP 1 status line carries the selected phrase`() = runBlocking {
        resourceScope {
            val server = nettyServer({ request ->
                Response(when (request.target()) {
                    "/quota" -> QuotaLimited
                    "/custom" -> Status(404, "Account absent")
                    else -> Status.Ok
                })
            }, host = "127.0.0.1")
            fun line(path: String) = Socket("127.0.0.1", server.port.number).use { socket ->
                socket.soTimeout = 5000
                socket.getOutputStream().write(
                    "GET /$path HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray()
                )
                socket.getInputStream().bufferedReader().use { reader ->
                    val first = reader.readLine()
                    reader.readText()
                    first
                }
            }
            assertEquals("HTTP/1.1 460 Quota Exceeded", line("quota"))
            assertEquals("HTTP/1.1 404 Account absent", line("custom"))
            assertEquals("HTTP/1.1 200 OK", line("normal"))
        }
    }

    @Test
    fun `each registry entry and vendor object is canonical for its number`() {
        val registry = setOf(100, 101, 102, 103, 104, 200, 201, 202, 203, 204, 205, 206, 207,
            208, 226, 300, 301, 302, 303, 304, 305, 306, 307, 308, 400, 401, 402, 403, 404, 405,
            406, 407, 408, 409, 410, 411, 412, 413, 414, 415, 416, 417, 418, 421, 422, 423, 424,
            425, 426, 428, 429, 431, 451, 500, 501, 502, 503, 504, 505, 506, 507, 508, 510, 511)
        val vendor = setOf(444, 494, 495, 496, 497, 499, 520, 521, 522, 523, 524, 525, 526, 530)
        val statuses = Status::class.java.declaredClasses.filter { Status::class.java.isAssignableFrom(it) }
            .mapNotNull { type -> type.fields.singleOrNull { it.name == "INSTANCE" }?.get(null) as? Status }
        assertEquals(registry + vendor, statuses.map { it.code }.toSet())
        assertEquals(registry.size + vendor.size, statuses.size)
        statuses.forEach {
            assertSame(it, Status(it.code))
            assertFalse(it.reason.isNullOrBlank())
        }
        for (number in 100..599) assertEquals(number, Status(number).code)
    }
}
