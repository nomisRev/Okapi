package observation

import http.server
import kotlinx.coroutines.*
private val work = Span("work")
suspend fun missingTracer() = work { }

private val wrongAttribute = Attributes<String>(
    AttributeKey.long("attempt"),
)

class WrongTest {
    @kotlin.test.Test
    suspend fun wrongAnnotation() {}
}

context(_: Tracer)
suspend fun implicitJob(): Unit = work {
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

context(_: Meter) fun wrongLabel(email: String) {
    val attempts = Counter<Outcome>("invitations.attempts", "outcome")
    attempts.increment(email)
}

val created = Counter("invitations.created")
fun missingMeter() = created.increment()

private val create = Span("create invitation", AttributeKey.long("lifetime"))

context(_: Tracer)
suspend fun wrongInput() = create("seven days") {}

suspend fun missingSpanTracer() = create(7L) {}

private val row = Attributes<Long>(AttributeKey.long("row.id"))
private val insert = Span("insert", attributes = AttributeKey.long("lifetime"), result = row)
private val find = Span("find", result = row)

context(_: Tracer)
suspend fun wrongResult() = insert(30L) { "wrong" }

context(_: Tracer)
suspend fun unexpectedNull() = find { null }

private val wrongNested = Attributes<String>(row.from { it })

context(_: Tracer)
suspend fun missingInput() = create { 42 }

private val checked = Span("check", error = ErrorClassifier.from<String, Outcome>("reason") { Outcome.Rejected }, result = row)

context(_: Tracer)
suspend fun missingRaise() = checked { 1L }

context(_: Tracer, _: arrow.core.raise.Raise<Int>)
suspend fun wrongRaise() = checked { 1L }

context(_: Tracer, _: arrow.core.raise.Raise<String>)
suspend fun wrongFailure(): Long = checked { raise(42) }

private val errors = invitations.apiError.classifyForServer()
private val rejected = Counter("rejected", dimension = errors)

context(_: Meter)
fun wrongDomain() = rejected.increment("private data")

private val unbounded = ErrorClassifier.from<invitations.ApiError, String>("reason") { it.toString() }

private val wrongPolicy = errors.failWhen { it == Outcome.Rejected }

fun unrelatedError(trace: RecordedTrace) = trace.spans(checked).single().raised(Int::class)

fun swappedSignals(registry: io.micrometer.core.instrument.MeterRegistry) =
    application(tracing = registry.metrics()) { [] }

fun unrelatedLabel() = invitations.apiError.reasons("reason", String::class to "other")

@OptIn(kotlin.experimental.ExperimentalTypeInference::class)
@OverloadResolutionByLambdaReturnType
private inline fun <E, reified K : Enum<K>> classification(name: String, noinline select: (E) -> K) =
    ErrorClassifier.from<E, K>(name, select = select)

private val missingTypeArgument = classification<invitations.ApiError>("reason") { Outcome.Rejected }

private val plain = http.Endpoint(http.Method.GET, "plain", http.ok(http.text()))

private val accidentalAcquisition = managedApplication {
    application {
        val auth: http.Authentication<String, String, invitations.ApiError> = http.Authentication(invitations.bearer) {
            managed.prometheus()
            it
        }
        [
            plain.server {
                arrow.fx.coroutines.resource.context.install({ Unit }) { _, _ -> }
                contextOf<arrow.fx.coroutines.ResourceScope>()
                "unsafe"
            },
            invitations.Api.invite.server(auth) { _, _ ->
                managed.prometheus()
                raise(invitations.ApiError.Unauthorized)
            }
        ]
    }
}
