package http

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class CompressionTest {
    private val gzip = ContentCoding("gzip") { it }
    private val br = ContentCoding("br") { it }
    private val text = Response(Status.Ok, ["Content-Type" to "text/plain", "Vary" to "Origin"], Content("text"))
    private fun serve(response: Response): HttpHandler = compression(gzip, br) { it.status == Status.Ok }.invoke { response }
    private fun request(value: String) = Request(Method.GET, [], headers = ["Accept-Encoding" to value])

    @Test
    fun `specific exclusions override wildcards and vary includes identity`() = runTest {
        val app = serve(text)
        for ([value, expected] in listOf(
            "" to null, "gzip;q=0" to null, "gzip;q=0.1, identity;q=1" to null, "gzip;q=NaN" to null,
            "gzip;q=0, *" to "br", "br;q=0.4, gzip;q=0.5" to "gzip", "x-gzip" to "gzip",
            "Br, GZIP" to "gzip", "*;q=0, identity" to null,
        )) {
            val answer = app(request(value))
            assertEquals(Status.Ok, answer.status, value)
            assertEquals(expected, answer.headers["Content-Encoding"], value)
            assertEquals(["Origin", "Accept-Encoding"], answer.headers.all("Vary"))
        }
        assertEquals(Status.NotAcceptable, app(request("*;q=0")).status)
        assertEquals(Status.NotAcceptable, app(request("identity;q=0, unknown")).status)
        assertEquals(null, app(Request(Method.GET, [])).headers["Content-Encoding"])
        val repeated = request("").copy(headers = ["Accept-Encoding" to "br", "Accept-Encoding" to "gzip;q=0"])
        assertEquals("br", app(repeated).headers["Content-Encoding"])
    }

    @Test
    fun `leave events and representations that cannot change alone`() = runTest {
        for (response in listOf(
            text.copy(headers = ["Content-Type" to "text/event-stream; charset=utf-8"]),
            text.copy(headers = ["Content-Type" to "image/png"]),
            text.copy(headers = text.headers + ("Content-Encoding" to "br")),
            text.copy(headers = text.headers + ("Content-Range" to "bytes 0-3/8")),
            text.copy(headers = text.headers + ("Cache-Control" to "public, no-transform")),
            text.copy(status = Status.NoContent),
        )) assertSame(response, compression(gzip).invoke { response }(request("gzip")))
    }
}
