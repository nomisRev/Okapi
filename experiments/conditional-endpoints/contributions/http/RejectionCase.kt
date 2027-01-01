package http

/** Only a case that explicitly opts in can render automatic failures of its own status. */
class RejectionCase<A> internal constructor(
    source: Case<A>, private val build: (List<InputIssue>) -> A,
) : Case<A>(source.status, source.part, source.description) {
    internal fun answer(problems: List<Problem>, accept: List<String>) =
        encode(build(problems.map { it.violation() }), accept)
}

fun <A> Case<A>.fromProblems(build: (List<InputIssue>) -> A) = RejectionCase(this, build)

internal fun List<Output<*>>.answerRejection(problems: List<Problem>, accept: List<String>): Response? {
    val status = problems.map { it.status }.distinct().singleOrNull() ?: Status.BadRequest
    for (output in this) {
        if (output is RejectionCase<*> && output.status == status) return output.answer(problems, accept)
    }
    return null
}
