package cost

import http.Endpoint
import http.HttpHandler
import http.Method.GET
import http.Operation
import http.Path
import http.Request
import http.Response
import http.Telemetry
import http.div
import http.ok
import http.routes
import http.server
import http.text
import http.with
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.measureTime
import kotlinx.coroutines.runBlocking

private class Mark : AbstractCoroutineContextElement(Mark) {
    companion object Key : CoroutineContext.Key<Mark>
}

private class Heard(override val context: CoroutineContext) : Telemetry.Exchange {
    override fun routed(operation: Operation) {}
    override fun end(response: Response?, failure: Throwable?) {}
}

fun main() = runBlocking {
    val all = (1..200).map { n -> Endpoint(GET, "r$n" / Path.int("id"), ok(text())) { id -> id }.server { "x" } }
    val plain = routes(all)
    val told = routes(all).with(object : Telemetry {
        override suspend fun server(request: Request): Telemetry.Exchange = Heard(kotlin.coroutines.EmptyCoroutineContext)
    })
    val traced = routes(all).with(object : Telemetry {
        override suspend fun server(request: Request): Telemetry.Exchange = Heard(Mark())
    })
    val request = Request(GET, ["r200", "7"])
    suspend fun each(handler: HttpHandler): Long = measureTime { repeat(2_000_000) { handler(request) } }.inWholeNanoseconds / 2_000_000
    repeat(4) { each(plain); each(told); each(traced) }
    repeat(3) { println("COST 200 routes, the last one: plain ${each(plain)} ns, told ${each(told)} ns, told with a context of its own ${each(traced)} ns") }
}
