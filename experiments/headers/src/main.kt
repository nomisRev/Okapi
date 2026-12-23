package experiment

import io.netty.buffer.Unpooled
import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.HttpHeaders
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.HttpRequestDecoder
import java.lang.management.ManagementFactory

/** A request of an API client, as it comes over the wire: 12 fields, `Accept` twice. */
val REQUEST: String = listOf(
    "POST /users/7/orders HTTP/1.1",
    "Host: api.example.com",
    "User-Agent: Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15",
    "Accept: application/json",
    "Accept: application/problem+json;q=0.9",
    "Accept-Encoding: gzip, deflate, br",
    "Accept-Language: en-GB,en;q=0.9",
    "Authorization: Bearer eyJhbGciOiJSUzI1NiIsImtpZCI6IjEifQ.eyJzdWIiOiJhZGEifQ.c2lnbmF0dXJl",
    "Content-Type: application/json",
    "Content-Length: 0",
    "Connection: keep-alive",
    "X-Request-Id: 4bf92f35-77b3-4da6-a3ce-929d0e0e4736",
    "Traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
).joinToString("\r\n", postfix = "\r\n\r\n")

/** The headers as Netty's own decoder makes them, with its names and its values. */
fun decoded(): HttpHeaders {
    val channel = EmbeddedChannel(HttpRequestDecoder())
    channel.writeInbound(Unpooled.copiedBuffer(REQUEST, Charsets.US_ASCII))
    val request = channel.readInbound<HttpRequest>()
    channel.finishAndReleaseAll()
    return request.headers()
}

@Volatile private var sink: Any? = null

private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

private fun allocated(): Long = threads.getThreadAllocatedBytes(Thread.currentThread().threadId())

private class Measured(val nanos: Double, val bytes: Double)

/** The median of 7 rounds, after a warm-up of as many rounds. Bytes are exact: what this thread allocated. */
private inline fun measure(iterations: Int, op: () -> Any?): Measured {
    repeat(7 * iterations) { sink = op() }
    val rounds = (1..7).map {
        val b0 = allocated()
        val t0 = System.nanoTime()
        repeat(iterations) { sink = op() }
        val t1 = System.nanoTime()
        val b1 = allocated()
        Measured((t1 - t0).toDouble() / iterations, (b1 - b0).toDouble() / iterations)
    }
    return Measured(rounds.map { it.nanos }.sorted()[3], rounds.map { it.bytes }.sorted()[3])
}

private fun usedAfterGc(): Long {
    val runtime = Runtime.getRuntime()
    repeat(5) { System.gc(); Thread.sleep(50) }
    return runtime.totalMemory() - runtime.freeMemory()
}

/**
 * What one copy keeps alive, in bytes: the heap that [count] copies hold after a GC, over [count].
 * The strings are not in it: a value is the `String` that Netty decoded, and a name the `String` that its `AsciiString` keeps,
 * so every candidate shares them with the wire. What is left is what the candidate adds around them.
 */
private fun <H> retained(candidate: Candidate<H>, count: Int = 100_000): Double {
    val wire = decoded()
    val before = usedAfterGc()
    val held = candidate.hold(wire, count)
    val after = usedAfterGc()
    sink = held
    return (after - before).toDouble() / count
}

private fun <H> run(candidate: Candidate<H>, iterations: Int) {
    println("%-8s %-9s %8s    %7.0f B".format(candidate.name, "retained", "", retained(candidate)))
    val wire = decoded()
    val copied = candidate.copy(wire)
    val response = candidate.respond("r-1")
    // `respond` and `lookup` go through `H` as well: for `flat`, `respond` boxes on the way out (16 B), and `lookup` takes the box.
    val results = listOf(
        "copy" to measure(iterations) { candidate.keep(wire) },
        "lookup" to measure(iterations) { candidate.lookup(copied) },
        "respond" to measure(iterations) { candidate.respond("r-1") },
        "write" to measure(iterations) { candidate.write(response) },
        "exchange" to measure(iterations) { candidate.exchange(wire) },
    )
    // One line per operation, for the table in README.md: candidate, operation, ns, bytes.
    for ([operation, m] in results) println("%-8s %-9s %8.1f ns %7.0f B".format(candidate.name, operation, m.nanos, m.bytes))
}

/** `-- <candidate> [iterations]`: one candidate per JVM. `-- list` prints the names. */
fun main(args: Array<String>) {
    val name = args.firstOrNull() ?: "list"
    if (name == "list") return println(candidates.joinToString(" ") { it.name })
    val candidate = candidates.single { it.name == name }
    run(candidate, args.getOrNull(1)?.toInt() ?: 2_000_000)
}
