package http

import arrow.core.raise.context.Raise
import arrow.core.raise.context.ensure
import arrow.core.raise.recover

// Layer 2: an endpoint is a value. `Endpoint(PUT, "users" / Path.int("id"), output, errors) { id -> … }`.

/** What an API offers at one method and path: an [Endpoint], a [Secured] one, or one that is [Given] a part. A list of them is an API. */
sealed interface Operation {
    val method: Method
    val path: Path<*>
    val documentation: Documentation

    /** The operation as documentation: no request and no value is needed for it. */
    fun describe(): String
}

/**
 * A request that carries an [I], answered by an error [E] or a success [O].
 * The [input] holds the captures of the [path] among its parts: it is built by the block that the path hands them to.
 */
sealed interface Endpoint<I, E, O> : Operation {
    override val method: Method
    override val path: Path<*>
    val output: Output<O>
    val errors: Output<E>
    val input: Part<I, InRequest>

    /** The request a client sends for [input]. */
    fun encode(input: I): Request

    override fun describe(): String
}

// Only the two overloads with no input writer. A user-supplied Part<Unit, *> can still write a request.
private val noInput = constant(Unit)

// `Endpoint` is an interface, so that `Endpoint(` is only ever one of the functions below:
// a constructor, also one that cannot be called, is in the list the compiler prints for a call that fits none of them.
private class Described<I, E, O>(
    override val method: Method,
    override val path: Path<*>,
    override val output: Output<O>,
    override val errors: Output<E>,
    override val input: Part<I, InRequest>,
    override val documentation: Documentation = Documentation(),
) : Endpoint<I, E, O> {
    private val name: String get() = "$method $path"

    init {
        // What the compiler cannot see is checked here, once, when the value is created:
        // a block that leaves a capture out, and a capture that was carried out of the block of another path.
        val inPath = path.captures.associate { it.name to it.scalar.type }
        val inInput = input.docs.filter { it.location == In.Path }.associate { it.name to it.type }
        for ([capture, type] in inPath) {
            val used = inInput[capture]
            check(used != null) { "$name: the path has the capture '$capture', but the input does not use it, so a client could not fill it in." }
            check(used == type) { "$name: the capture '$capture' is $type in the path and $used in the input." }
        }
        for (capture in inInput.keys - inPath.keys) error("$name: the input uses the capture '$capture', but the path does not have it.")

        val both = output.statuses intersect errors.statuses
        check(both.isEmpty()) { "$name: the statuses $both are both a success and an error." }
        check(errors.statuses.isEmpty() || !(output.statuses.all { it.failed } && errors.statuses.none { it.failed })) {
            "$name: the success has only the statuses ${output.statuses} and the errors only ${errors.statuses}. Are the two swapped?"
        }
    }

    /** What a client says that it reads: the media types of the bodies of every response, without their parameters. */
    val defaults: Headers = (output.cases + errors.cases).flatMap { case -> case.docs.flatMap { it.mediaTypes } }
        .map { it.type + "/" + it.subtype }.distinct().joinToString(", ").ifEmpty { null }
        ?.let { Headers.of("Accept" to it) } ?: Headers.Empty

    /** Whether no part of the response is a stream. Said once, so that a call does not look for it. */
    val whole: Boolean = output.cases.none { case -> case.docs.any { it.streamed } }

    override fun encode(input: I): Request {
        if (this.input !== noInput) return request(this.input.written(input))
        return Request(method, path.render(emptyMap()), headers = defaults)
    }

    override fun describe(): String = buildString {
        append(name)
        for (doc in input.docs.filter { it.location != In.Path }) {
            append("\n  ${doc.label}: ${doc.type}${if (doc.required) "" else " (optional)"}")
        }
        for (case in output.cases + errors.cases) {
            append("\n  -> ${case.status}")
            case.docs.forEach { append(" ${it.label}: ${it.type}") }
        }
    }

    override fun toString(): String = name
}

/** Human-readable details shared by the client, server and document generator. */
data class Documentation(
    val summary: String? = null,
    val description: String? = null,
    val tags: List<String> = [],
    val id: String? = null,
    val deprecated: Boolean = false,
    val examples: List<MessageExample> = [],
)

fun <I, E, O> Endpoint<I, E, O>.documented(
    summary: String? = documentation.summary,
    description: String? = documentation.description,
    tags: List<String> = documentation.tags,
    id: String? = documentation.id,
    deprecated: Boolean = documentation.deprecated,
): Endpoint<I, E, O> = documented(documentation.copy(summary, description, tags, id, deprecated))

internal fun <I, E, O> Endpoint<I, E, O>.documented(metadata: Documentation): Endpoint<I, E, O> =
    Described(method, path, output, errors, input, metadata)

/** A status that says that the request did not succeed: 4xx or 5xx. */
private val Status.failed: Boolean get() = kind == Status.Kind.ClientError || kind == Status.Kind.ServerError

internal fun Endpoint<*, *, *>.match(request: Request): Incoming? =
    if (request.method != method) null
    else path.match(request.path)?.let { Incoming(it, request.query, request.headers, request.body, ::Unreadable) }

/** The request of a client: what the input wrote, and an `Accept` for the responses, unless the input has one. */
internal fun Endpoint<*, *, *>.request(message: Outgoing): Request {
    val headers = message.headers.build()
    val defaults = (this as Described).defaults
    val sent = if (defaults.isEmpty() || "Accept" in headers) headers else headers + defaults
    return Request(method, path.render(message.captures), message.query.build(), sent, message.body)
}

internal inline fun <E, O> Endpoint<*, E, O>.encode(accept: List<String>, block: Raise<E>.() -> O): Response =
  recover({
    val o = block()
    output.encode(o, accept)
  }) { e -> errors.encode(e, accept) }

context(raise: Raise<E>)
internal suspend fun <E, O> Endpoint<*, E, O>.decode(response: Response): O {
  val errors = errors.decoder(response.status)?.invoke(response)
  ensure(errors == null) { errors }
  return output.decode(response)
}

/** Whether no part of the response of this endpoint is a stream: a response with one is read in a block. */
internal val Endpoint<*, *, *>.whole: Boolean get() = (this as Described).whole

private fun <I, E, O> endpoint(method: Method, path: Path<*>, input: Part<I, InRequest>, output: Output<O>, errors: Output<E>): Endpoint<I, E, O> =
    Described(method, path, output, errors, input)

internal fun <I, E, O> Endpoint<I, E, O>.connect(): Endpoint<I, E, O> =
    Described(Method.CONNECT, path, output, errors, input, documentation)

// The method, the path, the success, and the errors when there are any. The input is the block that ends the call.
// A path hands its captures to that block, in its order. A path without a capture is a string, and its block takes nothing.
// Without a block the captures are the input themselves: one is its value, two are a pair, three are a triple.

/** No input, and no error. */
fun <O> Endpoint(method: Method, path: String, output: Output<O>): Endpoint<Unit, Nothing, O> =
    endpoint(method, literal(path), noInput, output, Never)

/** No input. */
fun <E, O> Endpoint(method: Method, path: String, output: Output<O>, errors: Output<E>): Endpoint<Unit, E, O> =
    endpoint(method, literal(path), noInput, output, errors)

/** No error. */
fun <I, O> Endpoint(method: Method, path: String, output: Output<O>, input: () -> Part<I, InRequest>): Endpoint<I, Nothing, O> =
    endpoint(method, literal(path), input(), output, Never)

fun <I, E, O> Endpoint(
    method: Method,
    path: String,
    output: Output<O>,
    errors: Output<E>,
    input: () -> Part<I, InRequest>,
): Endpoint<I, E, O> = endpoint(method, literal(path), input(), output, errors)

/** The captures of the path are the input, and there is no error: one is its value, two are a pair, three are a triple. */
fun <T, O> Endpoint(method: Method, path: Captures<*, T>, output: Output<O>): Endpoint<T, Nothing, O> =
    endpoint(method, path, path.whole(), output, Never)

/** The captures of the path are the input. */
fun <T, E, O> Endpoint(method: Method, path: Captures<*, T>, output: Output<O>, errors: Output<E>): Endpoint<T, E, O> =
    endpoint(method, path, path.whole(), output, errors)

// The captures, in the order of the path, go to the block that builds the input:
// `Endpoint(GET, path, ok(…)) { owner, name -> Parts.Branches(…) }`.
// `F` is the type of that block. The path gives its parameters, and its result gives the input `I`,
// so these two functions serve a path with any number of captures.

@Suppress("UNCHECKED_CAST") // The result of an F is a Part<I, InRequest>.
fun <F : Function<Part<I, InRequest>>, I, O> Endpoint(method: Method, path: Path<F>, output: Output<O>, input: F): Endpoint<I, Nothing, O> =
    endpoint(method, path, path.input(input) as Part<I, InRequest>, output, Never)

@Suppress("UNCHECKED_CAST")
fun <F : Function<Part<I, InRequest>>, I, E, O> Endpoint(
    method: Method,
    path: Path<F>,
    output: Output<O>,
    errors: Output<E>,
    input: F,
): Endpoint<I, E, O> = endpoint(method, path, path.input(input) as Part<I, InRequest>, output, errors)
