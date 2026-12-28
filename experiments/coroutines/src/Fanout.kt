package experiment

import http.*
import kotlinx.coroutines.*

// End-to-end contention, including dispatch and joining the workers. All workers share one call.
internal fun fanout() = runBlocking {
    val request = Request(Method.GET, ["shared"])
    val done = CompletableDeferred(Unit)
    for (count in [0, 1, 16]) {
        val client = HttpClient {
            coroutineScope {
                val start = CompletableDeferred<Unit>()
                repeat(8) {
                    launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                        start.await()
                        repeat(count) { callWaitsFor(done) }
                    }
                }
                start.complete(Unit)
            }
            Response(Status.Ok)
        }
        val call: suspend () -> Unit = { check(client(request).status == Status.Ok) }
        val name = "fanout-" + count
        measure(name, 500, call)
        val result = measure(name, 1_000, call)
        check(done.isCompleted && !done.isCancelled)
        println("fanout $count ${result.nanos} ${result.bytes}")
    }
}
