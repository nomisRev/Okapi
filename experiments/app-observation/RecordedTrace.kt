package observation

import http.*
import kotlin.reflect.KClass

/** A snapshot after the check and any application teardown. Match by description identity. */
class RecordedTrace internal constructor(private val steps: List<Step>) {
    class Exchange internal constructor(
        val id: Int,
        val parent: Int?,
        val status: Status?,
        val reason: String?,
        val completion: Completion,
    )

    enum class Completion { Pending, Completed, Failed, Cancelled }

    class RecordedSpan<E> internal constructor(
        val id: Int, val parent: Int?, val reportedError: Boolean, private val errorType: KClass<*>?,
    ) {
        /** Exact class equality. No payload, serializer, class name or exported label is required. */
        fun raised(type: KClass<out E & Any>): Boolean = type == errorType
    }

    fun server(operation: Operation) = exchanges(operation, Side.Server)
    fun unrouted() = exchanges(null, Side.Server)
    fun client(operation: Operation) = exchanges(operation, Side.Client)

    private fun exchanges(operation: Operation?, side: Side): List<Exchange> =
        steps.filter { it.side == side && it.operation === operation }
            .map { Exchange(it.id, it.parent, it.status, it.reason, it.completion) }

    fun spans(span: Span<*, *>): List<RecordedSpan<Nothing>> = matching(span, null)

    fun <E> spans(span: FallibleSpan<*, E, *>): List<RecordedSpan<E>> = matching(span.span, span.error)

    private fun <E> matching(span: Span<*, *>, error: ErrorFields<E>?): List<RecordedSpan<E>> =
        steps.filter { it.span === span && it.error === error }
            .map { RecordedSpan(it.id, it.parent, it.reportedError, it.errorType) }
}

internal enum class Side { Server, Client }

internal data class Step(
    val id: Int,
    val parent: Int?,
    val name: String,
    val side: Side? = null,
    val operation: Operation? = null,
    val span: Span<*, *>? = null,
    val error: ErrorFields<*>? = null,
    val errorType: KClass<*>? = null,
    val status: Status? = null,
    val reason: String? = null,
    val completion: RecordedTrace.Completion = RecordedTrace.Completion.Pending,
    val reportedError: Boolean = false,
) {
    fun outcome(): String = when {
        reportedError -> " → typed error"
        completion == RecordedTrace.Completion.Failed -> " → failed"
        completion == RecordedTrace.Completion.Cancelled -> " → cancelled"
        status != null -> " → ${status.code}"
        completion == RecordedTrace.Completion.Completed -> " → no response"
        else -> ""
    }
}

suspend fun Route.record(check: Check) = HttpClient(routes(this)).record(check)

suspend fun Routes.record(check: Check) = HttpClient(routes(values)).record(check)
