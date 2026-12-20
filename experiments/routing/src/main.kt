package experiment

import http.Method
import http.Request
import http.around
import http.routes
import java.lang.management.ManagementFactory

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

/**
 * For one table, per request:
 * - `one`: a table of its first route alone, asked for that route. What a request costs without a search: the baseline.
 * - `first`: the whole table, asked for its first route.
 * - `all`: the whole table, asked for each of its routes in turn.
 * - `miss`: the whole table, asked for a path that no route has: 404.
 * - `around`: the whole table with every route inside a middleware that does nothing, asked for each route in turn.
 * - `fall`: `/users/{id: Int}` and `/users/{name}`, asked for `/users/ada`: the `Int` refuses it first.
 * - `caps`: `/a/{w: Int}/b/{x: Int}/c/{y}/d/{z}` alone, asked for it: what four captures cost.
 * - `uuids`: `/orgs/{org: Uuid}/repos/{repo: Uuid}` alone, asked for it: captures that cost more to parse.
 */
private fun run(name: String, iterations: Int) {
    val lines = table(name)
    val requests = lines.map { it.request }.toTypedArray()
    val whole = server(lines)
    val one = server(lines.take(1))
    val nowhere = Request(Method.GET, listOf("nowhere", "at", "all"))
    val wrapped = routes(lines.mapIndexed { index, line -> route(line, index.toString()).around { { next -> next } } })
    val users = listOf(Line(Method.GET, listOf("users", "{id:int}")), Line(Method.GET, listOf("users", "{name:string}")))
    val fall = server(users)
    val ada = Request(Method.GET, listOf("users", "ada"))
    val four = Line(Method.GET, listOf("a", "{w:int}", "b", "{x:int}", "c", "{y:string}", "d", "{z:string}"))
    val caps = server(listOf(four))
    val two = Line(Method.GET, listOf("orgs", "{org:uuid}", "repos", "{repo:uuid}"))
    val uuids = server(listOf(two))
    var next = 0
    val results = listOf(
        "one" to measure(iterations) { one.now(requests[0]) },
        "first" to measure(iterations) { whole.now(requests[0]) },
        "all" to measure(iterations) { whole.now(requests[next]).also { next = (next + 1) % requests.size } },
        "miss" to measure(iterations) { whole.now(nowhere) },
        "around" to measure(iterations) { wrapped.now(requests[next]).also { next = (next + 1) % requests.size } },
        "fall" to measure(iterations) { fall.now(ada) },
        "caps" to measure(iterations) { caps.now(four.request) },
        "uuids" to measure(iterations) { uuids.now(two.request) },
    )
    // One line per scenario, for the table in README.md: table, routes, scenario, ns, bytes.
    for ((scenario, m) in results) println(String.format(java.util.Locale.ROOT, "%-9s %4d %-6s %9.1f ns %7.0f B", name, lines.size, scenario, m.nanos, m.bytes))
}

/** `-- <table> [iterations]`: one table per JVM. The tables are in `resources/`. */
fun main(args: Array<String>) {
    run(args.firstOrNull() ?: "twitter", args.getOrNull(1)?.toInt() ?: 200_000)
}
