package http

import arrow.core.raise.context.Raise
import arrow.core.raise.context.ensure
import arrow.core.raise.recover
import kotlin.experimental.ExperimentalTypeInference
import kotlin.jvm.JvmName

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
sealed interface Endpoint<I, E, O> : ResponseOperation {
    companion object {
        fun <C> secured(security: Security<C, Security.Kind>): SecurityStart<C> = SecurityStart(security, [])
        fun <C> secured(security: Security<C, Security.Scoped>, scope: String, vararg scopes: String): SecurityStart<C> {
            val required: Set<String> = [scope]
            return SecurityStart(security, required + scopes)
        }
        fun get(path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.GET, literal(path))
        fun get(path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.GET, path)
        fun <F, I> get(path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, Method.GET, path)
        inline fun <F, I> get(build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = get(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("getEmptyPath")
        inline fun <P : Path0> get(build: PathDSL.() -> P): EndpointStart<PublicAccess> = get(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("getLiteral")
        inline fun <T : CharSequence> get(build: PathDSL.() -> T): EndpointStart<PublicAccess> = get(Path.build().toString())

        fun post(path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.POST, literal(path))
        fun post(path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.POST, path)
        fun <F, I> post(path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, Method.POST, path)
        inline fun <F, I> post(build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = post(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("postEmptyPath")
        inline fun <P : Path0> post(build: PathDSL.() -> P): EndpointStart<PublicAccess> = post(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("postLiteral")
        inline fun <T : CharSequence> post(build: PathDSL.() -> T): EndpointStart<PublicAccess> = post(Path.build().toString())

        fun put(path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.PUT, literal(path))
        fun put(path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.PUT, path)
        fun <F, I> put(path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, Method.PUT, path)
        inline fun <F, I> put(build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = put(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("putEmptyPath")
        inline fun <P : Path0> put(build: PathDSL.() -> P): EndpointStart<PublicAccess> = put(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("putLiteral")
        inline fun <T : CharSequence> put(build: PathDSL.() -> T): EndpointStart<PublicAccess> = put(Path.build().toString())

        fun patch(path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.PATCH, literal(path))
        fun patch(path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.PATCH, path)
        fun <F, I> patch(path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, Method.PATCH, path)
        inline fun <F, I> patch(build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = patch(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("patchEmptyPath")
        inline fun <P : Path0> patch(build: PathDSL.() -> P): EndpointStart<PublicAccess> = patch(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("patchLiteral")
        inline fun <T : CharSequence> patch(build: PathDSL.() -> T): EndpointStart<PublicAccess> = patch(Path.build().toString())

        fun delete(path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.DELETE, literal(path))
        fun delete(path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.DELETE, path)
        fun <F, I> delete(path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, Method.DELETE, path)
        inline fun <F, I> delete(build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = delete(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("deleteEmptyPath")
        inline fun <P : Path0> delete(build: PathDSL.() -> P): EndpointStart<PublicAccess> = delete(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("deleteLiteral")
        inline fun <T : CharSequence> delete(build: PathDSL.() -> T): EndpointStart<PublicAccess> = delete(Path.build().toString())

        fun head(path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.HEAD, literal(path))
        fun head(path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.HEAD, path)
        fun <F, I> head(path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, Method.HEAD, path)
        inline fun <F, I> head(build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = head(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("headEmptyPath")
        inline fun <P : Path0> head(build: PathDSL.() -> P): EndpointStart<PublicAccess> = head(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("headLiteral")
        inline fun <T : CharSequence> head(build: PathDSL.() -> T): EndpointStart<PublicAccess> = head(Path.build().toString())

        fun options(path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.OPTIONS, literal(path))
        fun options(path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.OPTIONS, path)
        fun <F, I> options(path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, Method.OPTIONS, path)
        inline fun <F, I> options(build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = options(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("optionsEmptyPath")
        inline fun <P : Path0> options(build: PathDSL.() -> P): EndpointStart<PublicAccess> = options(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("optionsLiteral")
        inline fun <T : CharSequence> options(build: PathDSL.() -> T): EndpointStart<PublicAccess> = options(Path.build().toString())

        fun trace(path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.TRACE, literal(path))
        fun trace(path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.TRACE, path)
        fun <F, I> trace(path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, Method.TRACE, path)
        inline fun <F, I> trace(build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = trace(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("traceEmptyPath")
        inline fun <P : Path0> trace(build: PathDSL.() -> P): EndpointStart<PublicAccess> = trace(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("traceLiteral")
        inline fun <T : CharSequence> trace(build: PathDSL.() -> T): EndpointStart<PublicAccess> = trace(Path.build().toString())

        fun connect(path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.CONNECT, literal(path))
        fun connect(path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.CONNECT, path)
        fun <F, I> connect(path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, Method.CONNECT, path)
        inline fun <F, I> connect(build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = connect(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("connectEmptyPath")
        inline fun <P : Path0> connect(build: PathDSL.() -> P): EndpointStart<PublicAccess> = connect(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("connectLiteral")
        inline fun <T : CharSequence> connect(build: PathDSL.() -> T): EndpointStart<PublicAccess> = connect(Path.build().toString())

        fun query(path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.QUERY, literal(path))
        fun query(path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, Method.QUERY, path)
        fun <F, I> query(path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, Method.QUERY, path)
        inline fun <F, I> query(build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = query(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("queryEmptyPath")
        inline fun <P : Path0> query(build: PathDSL.() -> P): EndpointStart<PublicAccess> = query(Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("queryLiteral")
        inline fun <T : CharSequence> query(build: PathDSL.() -> T): EndpointStart<PublicAccess> = query(Path.build().toString())

        fun method(method: Method, path: String): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, method, literal(path))
        fun method(method: Method, path: Path0): EndpointStart<PublicAccess> = EndpointStart(PublicAccess, method, path)
        fun <F, I> method(method: Method, path: Captures<F, I>): EndpointPath<PublicAccess, F, I> = EndpointPath(PublicAccess, method, path)
        inline fun <F, I> method(method: Method, build: PathDSL.() -> Captures<F, I>): EndpointPath<PublicAccess, F, I> = method(method, Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("methodEmptyPath")
        inline fun <P : Path0> method(method: Method, build: PathDSL.() -> P): EndpointStart<PublicAccess> = method(method, Path(build))
        @OptIn(kotlin.experimental.ExperimentalTypeInference::class)
        @OverloadResolutionByLambdaReturnType
        @kotlin.jvm.JvmName("methodLiteral")
        inline fun <T : CharSequence> method(method: Method, build: PathDSL.() -> T): EndpointStart<PublicAccess> = method(method, Path.build().toString())
    }

    override val method: Method
    override val path: Path<*>
    override val output: Output<O>
    val errors: Output<E>
    override val errorOutputs: List<Output<*>> get() = [errors]
    override val input: Part<I, InRequest>

    /** The request a client sends for [input]. */
    fun encode(input: I): Request

    override fun describe(): String
}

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
    val accept: String? = (output.cases + errors.cases).flatMap { case -> case.docs.flatMap { it.mediaTypes } }
        .map { it.type + "/" + it.subtype }.distinct().joinToString(", ").ifEmpty { null }

    /** Whether no part of the response is a stream. Said once, so that a call does not look for it. */
    val whole: Boolean = output.cases.none { case -> case.docs.any { it.streamed } }

    override fun encode(input: I): Request = request(this.input.written(input))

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

internal fun Operation.match(request: Request): Incoming? =
    if (request.method != method) null
    else path.match(request.path)?.let { Incoming(it, request.query, request.headers, request.body, ::Unreadable) }

/** The request of a client: what the input wrote, and an `Accept` for the responses, unless the input has one. */
internal fun Endpoint<*, *, *>.request(message: Outgoing): Request {
    val headers = message.headers.build()
    val accept = (this as Described).accept?.takeIf { "Accept" !in headers }
    return Request(method, path.render(message.captures), message.query.build(), if (accept == null) headers else headers + ("Accept" to accept), message.body)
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

internal fun <I, E, O> endpoint(
    method: Method,
    path: Path<*>,
    input: Part<I, InRequest>,
    output: Output<O>,
    errors: Output<E>,
    id: String? = null,
): Endpoint<I, E, O> =
    Described(method, path, output, errors, input, Documentation(id = id))

internal fun <I, E, O> Endpoint<I, E, O>.connect(): Endpoint<I, E, O> =
    Described(Method.CONNECT, path, output, errors, input, documentation)

// The method, the path, the success, and the errors when there are any. The input is the block that ends the call.
// A path hands its captures to that block, in its order. A path without a capture is a string, and its block takes nothing.
// Without a block the captures are the input themselves: one is its value, two are a pair, three are a triple and four through nine form tuples.

/** No input, and no error. */
fun <O> Endpoint(method: Method, path: String, output: Output<O>): Endpoint<Unit, Nothing, O> =
    endpoint(method, literal(path), constant(Unit), output, Never)

/** No input. */
fun <E, O> Endpoint(method: Method, path: String, output: Output<O>, errors: Output<E>): Endpoint<Unit, E, O> =
    endpoint(method, literal(path), constant(Unit), output, errors)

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

/** The captures of the path are the input, and there is no error: one is its value, two are a pair, three are a triple and four through nine form tuples. */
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
