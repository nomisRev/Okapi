package http

/** Reusable error codecs in declaration order. These describe errors; they never hold results. */
sealed interface ErrorDescription {
    val outputs: List<Output<*>>
}

data object NoErrors : ErrorDescription {
    override val outputs: List<Output<*>> = []
}

class ErrorMore<P : ErrorDescription, E> internal constructor(
    val previous: P,
    val output: Output<E>,
) : ErrorDescription {
    override val outputs: List<Output<*>> = previous.outputs + output
    init {
        val statuses = outputs.flatMap { it.cases }.map { it.status }
        check(statuses.distinct().size == statuses.size) { "Two errors declare the same status." }
        check(outputs.count { it.handlesMalformed } <= 1) { "Two answers for malformed requests." }
    }
}

typealias ErrorOne<E> = ErrorMore<NoErrors, E>

fun <E> errors(output: Output<E>): ErrorOne<E> = ErrorMore(NoErrors, output)
inline fun <reified E : Status> errors(status: E): ErrorOne<E> = errors(case(status))
fun <D : ErrorDescription, E> D.errors(output: Output<E>): ErrorMore<D, E> = ErrorMore(this, output)
inline fun <D : ErrorDescription, reified E : Status> D.errors(status: E): ErrorMore<D, E> = errors(case(status))
