package experiment

import http.Method
import http.Request
import http.around
import http.routes
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

@Volatile private var sink: Any? = null

private class Measured(val nanos: Double, val bytes: Double?)

/**
 * The median of 7 rounds, after a warm-up of as many rounds. [allocated] is what this thread has allocated so far, in bytes,
 * where the platform says it: the JVM does, Wasm and native do not.
 */
private inline fun measure(iterations: Int, noinline allocated: () -> Long?, op: () -> Any?): Measured {
    repeat(7 * iterations) { sink = op() }
    val rounds = (1..7).map {
        val b0 = allocated()
        val t0 = TimeSource.Monotonic.markNow()
        repeat(iterations) { sink = op() }
        val nanos = t0.elapsedNow().inWholeNanoseconds
        val b1 = allocated()
        Measured(nanos.toDouble() / iterations, if (b0 == null || b1 == null) null else (b1 - b0).toDouble() / iterations)
    }
    return Measured(rounds.map { it.nanos }.sorted()[3], rounds.mapNotNull { it.bytes }.sorted().getOrNull(3))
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
 * - `wuuids`: the same inside a middleware that does nothing. A route inside one parses its captures twice:
 *   what that costs is `wuuids` less `uuids` less what a middleware costs, which `wplain` less `plain` says.
 * - `plain`: `/orgs/x/repos/y` alone, asked for it; `wplain`: the same inside a middleware that does nothing.
 */
fun run(name: String, iterations: Int, allocated: () -> Long?) {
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
    val noop: (http.Operation) -> http.Middleware = { { next -> next } }
    val wuuids = routes(listOf(route(two, "0").around(noop)))
    val words = Line(Method.GET, listOf("orgs", "x", "repos", "y"))
    val plain = server(listOf(words))
    val wplain = routes(listOf(route(words, "0").around(noop)))
    var next = 0
    val results = listOf(
        "one" to measure(iterations, allocated) { one.now(requests[0]) },
        "first" to measure(iterations, allocated) { whole.now(requests[0]) },
        "all" to measure(iterations, allocated) { whole.now(requests[next]).also { next = (next + 1) % requests.size } },
        "miss" to measure(iterations, allocated) { whole.now(nowhere) },
        "around" to measure(iterations, allocated) { wrapped.now(requests[next]).also { next = (next + 1) % requests.size } },
        "fall" to measure(iterations, allocated) { fall.now(ada) },
        "caps" to measure(iterations, allocated) { caps.now(four.request) },
        "uuids" to measure(iterations, allocated) { uuids.now(two.request) },
        "wuuids" to measure(iterations, allocated) { wuuids.now(two.request) },
        "plain" to measure(iterations, allocated) { plain.now(words.request) },
        "wplain" to measure(iterations, allocated) { wplain.now(words.request) },
    )
    // One line per scenario, for the table in README.md: table, routes, scenario, ns, bytes.
    for ((scenario, m) in results) {
        val bytes = m.bytes?.let { "${fixed(it, 0).padStart(7)} B" } ?: ""
        println("${name.padEnd(9)} ${lines.size.toString().padStart(4)} ${scenario.padEnd(6)} ${fixed(m.nanos, 1).padStart(9)} ns $bytes".trimEnd())
    }
}

/** [x] with [decimals] digits after the point, the same on every platform: `String.format` is the JVM's. */
private fun fixed(x: Double, decimals: Int): String {
    var scale = 1L
    repeat(decimals) { scale *= 10 }
    val n = kotlin.math.round(x * scale).toLong()
    return if (decimals == 0) "$n" else "${n / scale}.${(n % scale).toString().padStart(decimals, '0')}"
}
