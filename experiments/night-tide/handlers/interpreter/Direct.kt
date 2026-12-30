package http

/** Documentation and credential checks unwrap the same wire contract for every arity. */
interface DirectOperation : Operation {
    val operation: Operation
}

/** Type-only input markers keep zero-argument and input-taking handlers unambiguous. */
sealed interface InputPresent
sealed interface InputAbsent

/** Already encoded HTTP responses cross the existing authentication interpreter. */
internal class Encoded(private val output: Output<*>) : Output<Response>() {
    override val cases get() = output.cases
    override fun encode(value: Response, accept: List<String>) = value
    override fun select(value: Response): Case<Response> = error("Encoded responses are written directly")
    override fun decoder(status: Status): (suspend (Response) -> Response)? = error("Use the declared codecs")
}

internal class DirectFailures<A>(private val access: Output<A>, private val all: List<Output<*>>) : Output<A>() {
    override val cases = all.flatMap { it.cases }
    init {
        check(cases.map { it.status }.distinct().size == cases.size) { "Two errors declare the same status." }
        check(all.count { it.handlesMalformed } <= 1) { "Two answers for malformed requests." }
    }
    override val unreadable get() = access.unreadable
    override val handlesMalformed get() = all.any { it.handlesMalformed }
    override fun select(value: A) = access.select(value)
    override fun decoder(status: Status) = access.decoder(status)
    override fun malformedResponse(problems: List<Problem>, accept: List<String>): Response? =
        all.firstNotNullOfOrNull { it.malformedResponse(problems, accept) }
}
