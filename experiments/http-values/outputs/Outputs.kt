package http

import arrow.core.Either

// Compose complete outputs. Flatten only the descriptions and the status lookup.
internal class Branches<E>(
    branches: List<Output<out E>>,
    private val write: (E, List<String>) -> Response,
) : Output<E>() {
    override val cases = branches.flatMap { it.cases }
    private val byStatus = buildMap {
        for (branch in branches) for (case in branch.cases) {
            check(put(case.status, branch) == null) {
                "The status ${case.status} is declared more than once. A client cannot distinguish the responses."
            }
        }
    }

    override val unreadable = branches.mapNotNull { it.unreadable }.also {
        check(it.size <= 1) { "Multiple branches answer malformed requests." }
    }.singleOrNull()

    override fun encode(value: E, accept: List<String>) = write(value, accept)
    override fun decoder(status: Status): (suspend (Response) -> E)? = byStatus[status]?.decoder(status)
}

// A handwritten exhaustive split for callers without the processor.
fun <E, A : E, B : E> output(
    first: Output<A>, second: Output<B>, split: (E) -> Either<A, B>,
): Output<E> = Branches<E>(listOf(first, second)) { value, accept ->
    when (val branch = split(value)) {
        is Either.Left -> first.encode(branch.value, accept)
        is Either.Right -> second.encode(branch.value, accept)
    }
}

// One application-owned wrapper for a family from a different module.
fun <A, B> Output<A>.transform(to: (A) -> B, from: (B) -> A): Output<B> =
    TransformedOutput(this, to, from)

private class TransformedOutput<A, B>(
    val original: Output<A>, val to: (A) -> B, val from: (B) -> A,
) : Output<B>() {
    override val cases = original.cases
    override val unreadable = original.unreadable?.let { read -> { problems: List<Problem> -> to(read(problems)) } }
    override fun encode(value: B, accept: List<String>) = original.encode(from(value), accept)
    override fun decoder(status: Status): (suspend (Response) -> B)? =
        original.decoder(status)?.let { decode -> { response -> to(decode(response)) } }
}
