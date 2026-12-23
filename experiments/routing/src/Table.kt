package experiment

import http.Capture
import http.Captures
import http.Endpoint
import http.HttpHandler
import http.Method
import http.InRequest
import http.Part
import http.Parts
import http.Pair
import http.Triple
import http.Path
import http.Path1
import http.Path2
import http.Path3
import http.Path4
import http.Path5
import http.Request
import http.Response
import http.Route
import http.div
import http.ok
import http.routes
import http.server
import http.text
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn

/** One line of a `.routes` file: `GET repos/{owner:string}/{issue_number:int}`. */
class Line(val method: Method, val segments: List<String>) {
    /** A request for this line: an `int` capture is `42`, a `string` one is `x`. */
    val request: Request = Request(method, segments.map { if (it.startsWith('{')) sample(it) else it })

    private fun sample(capture: String): String = when {
        capture.endsWith(":int}") -> "42"
        capture.endsWith(":uuid}") -> "123e4567-e89b-12d3-a456-426614174000"
        else -> "x"
    }

    override fun toString(): String = "$method /" + segments.joinToString("/")
}

/** The names of the route tables, smallest first. */
val tables: List<String> = listOf("qualtrics", "twitter", "github")

/** The route table of [name]: `src/tables/<name>.kt`. */
fun table(name: String): List<Line> =
    when (name) { "qualtrics" -> qualtrics; "twitter" -> twitter; "github" -> github; else -> error("no table $name") }.lines().filter { it.isNotBlank() }.map { line ->
        val [method, path] = line.split(' ', limit = 2)
        Line(Method(method), path.split('/').filter { it.isNotEmpty() })
    }

/** The route of [line]. Its handler answers its own [label], so a test can tell which route answered. */
fun route(line: Line, label: String): Route {
    var path: Any = ""
    for (segment in line.segments) path = extend(path, if (segment.startsWith('{')) capture(segment) else segment)
    val output = ok(text())
    @Suppress("UNCHECKED_CAST")
    return when (path) {
        is String -> Endpoint(line.method, path, output).server { label }
        is Captures<*, *> -> Endpoint(line.method, path as Captures<*, Any?>, output).server { label }
        is Path4<*, *, *, *> -> Endpoint(line.method, path as Path4<Any?, Any?, Any?, Any?>, output, all4).server { label }
        is Path5<*, *, *, *, *> -> Endpoint(line.method, path as Path5<Any?, Any?, Any?, Any?, Any?>, output, all5).server { label }
        else -> error("$line has more captures than this experiment builds")
    }
}

fun server(lines: List<Line>): HttpHandler = routes(lines.mapIndexed { index, line -> route(line, index.toString()) })

private typealias In = Part<Any?, InRequest>
@Suppress("UNCHECKED_CAST")
private val all4: (In, In, In, In) -> In = { a, b, c, d -> Parts.Pair(Parts.Pair(a, b), Parts.Pair(c, d)) as In }
@Suppress("UNCHECKED_CAST")
private val all5: (In, In, In, In, In) -> In = { a, b, c, d, e -> Parts.Pair(Parts.Triple(a, b, c), Parts.Pair(d, e)) as In }

private fun capture(segment: String): Capture<*> {
    val [name, kind] = segment.removeSurrounding("{", "}").split(':')
    return when (kind) {
        "int" -> Path.int(name)
        "uuid" -> Path.uuid(name)
        else -> Path.string(name)
    }
}

@Suppress("UNCHECKED_CAST")
private fun extend(path: Any, segment: Any): Any = when (path) {
    is String -> if (segment is String) (if (path.isEmpty()) segment else "$path/$segment") else path / (segment as Capture<Any?>)
    is Path1<*> -> if (segment is String) (path as Path1<Any?>) / segment else (path as Path1<Any?>) / (segment as Capture<Any?>)
    is Path2<*, *> -> if (segment is String) (path as Path2<Any?, Any?>) / segment else (path as Path2<Any?, Any?>) / (segment as Capture<Any?>)
    is Path3<*, *, *> -> if (segment is String) (path as Path3<Any?, Any?, Any?>) / segment else (path as Path3<Any?, Any?, Any?>) / (segment as Capture<Any?>)
    is Path4<*, *, *, *> -> if (segment is String) (path as Path4<Any?, Any?, Any?, Any?>) / segment else (path as Path4<Any?, Any?, Any?, Any?>) / (segment as Capture<Any?>)
    is Path5<*, *, *, *, *> -> if (segment is String) (path as Path5<Any?, Any?, Any?, Any?, Any?>) / segment else error("more than 5 captures")
    else -> error("$path")
}

private object NoWait : Continuation<Any?> {
    override val context = EmptyCoroutineContext
    override fun resumeWith(result: Result<Any?>) = error("a handler of this experiment never suspends")
}

/** The response of [handler], called on this thread with no coroutine machinery: none of these handlers suspends. */
@Suppress("UNCHECKED_CAST")
fun HttpHandler.now(request: Request): Response {
    val result = (this as suspend Request.() -> Response).startCoroutineUninterceptedOrReturn(request, NoWait as Continuation<Response>)
    check(result !== COROUTINE_SUSPENDED)
    return result as Response
}
