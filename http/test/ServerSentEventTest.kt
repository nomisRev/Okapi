package http

import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ServerSentEventTest {
    @Test
    fun `a typed client reads names and retains the last ID and retry hint`() = runTest {
        val feed = Endpoint(Method.GET, "feed", ok(json.serverSentEvents<Int>()))
        val first = ServerSentEvent(1, "tick", "α", 250)
        val server = routes(feed.server { flowOf(first, ServerSentEvent(2), ServerSentEvent(3, id = "")) })
        val call = feed.client(HttpClient(server))
        assertEquals([first, ServerSentEvent(2, null, "α", 250), ServerSentEvent(3, null, "", 250)], call { it.toList() })
    }

    @Test
    fun `a BOM and fields cut anywhere follow the event stream rules`() = runTest {
        val bytes = ("\uFEFFid: 7\r\nretry: 25\nevent: unused\n\n: comment\nid: bad\u0000\nretry: +1\n" +
            "event: tick\ndata: hé\rdata:  two\r\rid\n\ndata\n\ndata: lost").encodeToByteString()
        for (i in 0..bytes.size) {
            val chunks = flowOf(bytes.substring(0, i), bytes.substring(i))
            assertEquals(
                [ServerSentEvent("hé\n two", "tick", "7", 25), ServerSentEvent("", null, "", 25)],
                chunks.readEvents(1024, ::ServerSentEvent).toList(),
            )
        }
    }

    @Test
    fun `a field cannot inject another line`() {
        assertFailsWith<IllegalArgumentException> { ServerSentEvent(1, "tick\ndata: 2") }
        assertFailsWith<IllegalArgumentException> { ServerSentEvent(1, id = "a\rb") }
        assertFailsWith<IllegalArgumentException> { ServerSentEvent(1, retryMillis = -1) }
    }
}
