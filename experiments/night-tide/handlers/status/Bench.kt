package bench

import http.*
import io.netty.handler.codec.http.HttpResponseStatus
import kotlinx.coroutines.runBlocking

// Read the actual resolved dependencies so javac and the forked JVMs use the identical build.
fun main() = println("BENCH_CP=" + System.getProperty("java.class.path"))

class Calls {
    private val codes = IntArray(1024) { intArrayOf(200, 201, 202, 204, 301, 304, 400, 401, 403, 404, 409, 422, 429, 500, 502, 503)[it * 31 % 16] }
    private var i = 0
    private fun next() = codes[i++ and 1023]
    fun known(): Response = Response(Status(next()))
    fun unknown(): Response = Response(Status(460 + (i++ and 7)))
    fun constant(): Response = Response(Status.NoContent)
    fun parse(): Boolean = Status(next()).bodiless
    private val statuses = codes.map { Status(it) }.toTypedArray()
    fun netty(): HttpResponseStatus {
        val status = statuses[i++ and 1023]
        return NETTY_MAPPING
    }
    private val endpoint = Endpoint.get("bench").errors(case(Status.NotFound)).returns(Status.NoContent)
    private val request = endpoint.encode(Unit)
    private val handler = routes(endpoint.server { })
    private val failure = routes(endpoint.server { raise(Unit) })
    private val typed = Endpoint.get("bench").errors(Status.NotFound).returns(Status.NoContent)
    private val declared = routes(typed.server { raise(DECLARED_ERROR) })
    // A real captured path exercises decoding and a data-dependent response.
    private val lookup = Endpoint.get { "stock" / int("key") }
        .errors(Status.NotFound).returns(Status.NoContent)
    private val requests = Array(256) { lookup.encode((it * 73) and 255) }
    private val stock = routes(lookup.server { key -> if (key < 64) raise(DECLARED_ERROR) })
    fun mixed(): Int = runBlocking {
        var sum = 0
        for (next in requests) sum += stock(next).status.code
        sum
    }
    fun declared(): Int = runBlocking {
        var sum = 0
        repeat(256) { sum += declared(request).status.code }
        sum
    }
    fun success(): Int = runBlocking {
        var sum = 0
        repeat(256) { sum += handler(request).status.code }
        sum
    }
    fun failure(): Int = runBlocking {
        var sum = 0
        repeat(256) { sum += failure(request).status.code }
        sum
    }
}
