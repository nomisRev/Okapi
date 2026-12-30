package http

import kotlin.reflect.KProperty

/** The actual request and response codecs of an HTTP operation, independent of its error arity. */
sealed interface ResponseOperation : Operation {
    val input: Part<*, InRequest>
    val output: Output<*>
    val errorOutputs: List<Output<*>>
}

/** Authentication requirements shared by single-error and independent-error operations. */
sealed interface SecuredOperation<C> : Operation {
    val security: Security<C, Security.Kind>
    val scopes: Set<String>
    val stepUp: StepUp?
}

/** A type-only distinction: omitting parameters differs from explicitly supplying Unit. */
sealed interface InputPresent
sealed interface InputAbsent

internal class EndpointDefinition<I, O>(
    val method: Method,
    val path: Path<*>,
    val input: Part<I, InRequest>,
    val output: Output<O>,
    val errors: List<Output<*>>,
    val documentation: Documentation,
) {
    init {
        val name = "$method $path"
        val captures = path.captures.associate { it.name to it.scalar.type }
        val supplied = input.docs.filter { it.location == In.Path }.associate { it.name to it.type }
        for ([capture, type] in captures) {
            check(supplied[capture] != null) { "$name: the path has the capture '$capture', but the input does not use it, so a client could not fill it in." }
            check(supplied[capture] == type) { "$name: the capture '$capture' is $type in the path and ${supplied[capture]} in the input." }
        }
        for (capture in supplied.keys - captures.keys) error("$name: the input uses the capture '$capture', but the path does not have it.")
        val failures = errors.flatMap { it.cases }.map { it.status }
        check(failures.distinct().size == failures.size) { "$name: two errors declare the same status." }
        check(errors.count { it.handlesMalformed } <= 1) { "$name: two answers for malformed requests." }
        val both = output.statuses intersect failures.toSet()
        check(both.isEmpty()) { "$name: the statuses $both are both a success and an error." }
        check(failures.isEmpty() || !(output.statuses.all { it.code >= 400 } && failures.none { it.code >= 400 })) {
            "$name: the success has only the statuses ${output.statuses} and the errors only $failures. Are the two swapped?"
        }
    }

    private val accept = (output.cases + errors.flatMap { it.cases })
        .flatMap { it.docs }.flatMap { it.mediaTypes }.map { it.type + "/" + it.subtype }
        .distinct().joinToString(", ").ifEmpty { null }
    val whole = (output.cases + errors.flatMap { it.cases }).none { c -> c.docs.any { it.streamed } }

    fun request(message: Outgoing): Request {
        val headers = message.headers.build()
        return Request(method, path.render(message.captures), message.query.build(),
            if (accept == null || "Accept" in headers) headers else headers + ("Accept" to accept), message.body)
    }

    fun malformed(problems: List<Problem>, accept: List<String>): Response? =
        errors.firstNotNullOfOrNull { it.malformedResponse(problems, accept) }

    fun documented(metadata: Documentation) = EndpointDefinition(method, path, input, output, errors, metadata)
}

/** A finished builder declaration. Each generated family retains its independent error types. */
abstract class EndpointValue<S, I, O, Self : EndpointValue<S, I, O, Self>> internal constructor(
    internal val definition: EndpointDefinition<I, O>,
) : ResponseOperation {
    final override val method get() = definition.method
    final override val path get() = definition.path
    final override val documentation get() = definition.documentation
    final override val input get() = definition.input
    final override val output get() = definition.output
    final override val errorOutputs get() = definition.errors
    internal abstract fun copy(definition: EndpointDefinition<I, O>): Self

    fun documented(
        summary: String? = documentation.summary,
        description: String? = documentation.description,
        tags: List<String> = documentation.tags,
        id: String? = documentation.id,
        deprecated: Boolean = documentation.deprecated,
    ): Self = copy(definition.documented(documentation.copy(summary, description, tags, id, deprecated)))

    fun id(value: String): Self = documented(id = value)
    fun requestExample(value: I, name: String = "default", accept: List<String> = []): Self =
        adding(input.sample(value, name, accept, null))
    fun responseExample(value: O, name: String = "default", accept: List<String> = []): Self =
        adding(output.sample(value, name, accept))
    fun example(input: I, output: O, name: String = "default"): Self =
        requestExample(input, name).responseExample(output, name)

    /** Select one declared codec explicitly; equal payload types need not identify the same wire meaning. */
    fun <E> errorExample(using: Output<E>, value: E, name: String = "default", accept: List<String> = []): Self {
        require(errorOutputs.any { it === using }) { "The example must use one of this endpoint's declared error codecs." }
        return adding(using.sample(value, name, accept))
    }

    private fun adding(sample: MessageExample): Self {
        require(documentation.examples.none { it.overlaps(sample) }) {
            "$this already has an example named '${sample.name}' for this field or body. Give the next example another name."
        }
        return copy(definition.documented(documentation.copy(examples = documentation.examples + sample)))
    }

    @Suppress("UNCHECKED_CAST") // Each final family binds Self to its own type.
    operator fun provideDelegate(owner: Any?, property: KProperty<*>): Self {
        val named = if (documentation.id == null) id(property.name) else this as Self
        if (owner is Group) owner.add(named)
        return named
    }
    @Suppress("UNCHECKED_CAST") // Each final family binds Self to its own type.
    operator fun getValue(owner: Any?, property: KProperty<*>): Self = this as Self

    internal fun requireReadableErrors() {
        check(errorOutputs.none { output -> output.cases.any { c -> c.docs.any { it.streamed } } }) {
            "$this: a raised error leaves the response scope. Recover and collect its streamed body inside `exchange(http, …) { response -> … }`."
        }
    }

    internal fun requireWhole() {
        requireReadableErrors()
        check(definition.whole) { "$this: a part of its response is a stream, and a stream is read in a block. Its client is `streaming(http)`, and not `client(http)`." }
    }

    override fun describe(): String = buildString {
        append("$method $path")
        if (this@EndpointValue is SecuredOperation<*>) {
            val secured = this@EndpointValue
            val asked = if (secured.scopes.isEmpty()) "" else secured.scopes.joinToString(", ", " (", ")")
            val optional = if (secured.security.required) "" else ", optional"
            append("\n  security: ${secured.security.scheme}$asked${secured.stepUp?.let { " [$it]" }.orEmpty()}$optional")
            secured.security.parameters.forEach { append("\n  ${it.label}: ${it.type}${if (it.required) "" else " (optional)"}") }
        }
        for (doc in input.docs.filter { it.location != In.Path }) append("\n  ${doc.label}: ${doc.type}${if (doc.required) "" else " (optional)"}")
        for (case in output.cases + errorOutputs.flatMap { it.cases }) {
            append("\n  -> ${case.status}")
            case.docs.forEach { append(" ${it.label}: ${it.type}") }
        }
    }
    override fun toString(): String = "$method $path"
}

internal suspend fun <C, R> securedExchange(
    operation: SecuredOperation<C>, http: HttpClient,
    encode: (C) -> Request, read: suspend (Response) -> R,
): R {
    val security = operation.security
    val send = http.sender(security) ?: security.whenNotGiven(http)
        ?: error("$operation is secured with $security, and this client was given no credential for it: `client.with(security) { … }`.")
    return http.exchange({ handler -> send(Call(encode, handler)) }, read)
}

internal suspend fun checkStepUp(response: Response) {
    if (response.status == Status.Unauthorized) StepUp.asked(response.headers)?.let {
        response.body.discard()
        throw StepUpRequired(it)
    }
}
