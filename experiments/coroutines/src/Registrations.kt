package experiment

import http.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.flow
import kotlinx.io.bytestring.encodeToByteString

@Volatile private var observedStatus: Status? = null

// A completed upload isolates registration and the uncontended wait from any network delay.
internal fun registrations() = runBlocking {
    val request = Request(Method.GET, ["hello"])
    val done = CompletableDeferred(Unit)
    val chunk = "ok".encodeToByteString()
    val plain = HttpClient { Response(Status.Ok, body = Content(chunk)) }
    val upload = HttpClient { callWaitsFor(done); Response(Status.Ok, body = Content(chunk)) }
    val both = HttpClient {
        callWaitsFor(done)
        Response(Status.Ok, body = Content(flow { emit(chunk) }))
    }
    val twice: Middleware = { next -> { req -> next(req); next(req) } }
    val retry = both.with(twice)
    for ([label, client] in ["bytes" to plain, "upload" to upload, "both" to both, "retry" to retry]) {
        val n = if (client === retry) 15_000 else 40_000
        repeat(2) { measure(label, n) { observedStatus = client(request).status } }
        val result = measure(label, n) { observedStatus = client(request).status }
        check(observedStatus == Status.Ok)
        println("register $label ${result.nanos} ${result.bytes}")
    }
}
