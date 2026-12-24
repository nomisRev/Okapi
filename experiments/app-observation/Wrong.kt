package observation
import kotlinx.coroutines.launch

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
