package observation

import kotlinx.coroutines.*

suspend fun missingTracer() = span("outside") { }

fun wrongAttribute(work: Span) {
    work[AttributeKey.long("attempt")] = "one"
}

class WrongTest {
    @kotlin.test.Test
    suspend fun wrongAnnotation() {}
}

context(_: Tracer)
suspend fun implicitJob(): Unit = span("work") {
    launch { }
}

val implicitBackground = application {
    launch { }
    []
}

val accidentalShutdown = application {
    server.cancel()
    server.cancel(CancellationException("stop"))
    server.cancel("stop")
    server.cancel("stop", Exception())
    []
}

enum class Outcome { Created, Rejected }

fun wrongLabel(meter: Meter, email: String) {
    val attempts = meter.counter<Outcome>("invitations.attempts", "outcome")
    attempts.increment(email)
}
