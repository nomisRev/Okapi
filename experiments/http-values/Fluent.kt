package http

// Keep the type of the input block until the caller supplies it.
class RequestStep<in F, I> internal constructor(
    internal val method: Method,
    internal val path: Path<F>,
    internal val part: Part<I, InRequest>,
)

operator fun Method.invoke(path: String): RequestStep<() -> Part<*, InRequest>, Unit> =
    RequestStep(this, Path0(words(path)), constant(Unit))

operator fun <F, T> Method.invoke(path: Captures<F, T>): RequestStep<F, T> =
    RequestStep(this, path, path.whole())

@Suppress("UNCHECKED_CAST") // The result of F is a Part<I, InRequest>, just as in Endpoint.
fun <F : Function<Part<I, InRequest>>, I> RequestStep<F, *>.input(block: F): RequestStep<Nothing, I> =
    RequestStep(method, path, path.input(block) as Part<I, InRequest>)

class Responses<I, E> internal constructor(
    private val request: RequestStep<*, I>,
    private val errors: Output<E>,
) {
    fun <O> returns(output: Output<O>): Endpoint<I, E, O> =
        endpoint(request.method, request.path, request.part, output, errors)
}

fun <I, E> RequestStep<*, I>.errors(errors: Output<E>) = Responses(this, errors)

fun <I, O> RequestStep<*, I>.returns(output: Output<O>) = errors(Never).returns(output)
