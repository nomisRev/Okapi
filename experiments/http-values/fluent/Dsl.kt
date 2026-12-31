package http

import kotlin.experimental.ExperimentalTypeInference
import kotlin.jvm.JvmName

sealed interface EndpointBase

// S carries the shared contract. F keeps the arity until parameters replaces the default input.
class RequestStep<in F, I, S> internal constructor(
    internal val base: S,
    internal val method: Method,
    internal val path: Captures<F, *>,
    internal val id: String?,
    internal val input: () -> Part<I, InRequest>,
) {
    fun id(value: String) = RequestStep(base, method, path, value, input)
    fun <E> errors(output: Output<E>) = ResponseStep(base, method, path, id, input(), output)
}

@Suppress("UNCHECKED_CAST") // As in Endpoint, F returns Part<I, InRequest>.
fun <F : Function<Part<I, InRequest>>, I, S> RequestStep<F, *, S>.parameters(block: F): RequestStep<Nothing, I, S> {
    val part = path.input(block) as Part<I, InRequest>
    return RequestStep(base, method, path, id) { part }
}

class ResponseStep<I, S, E> internal constructor(
    internal val base: S,
    private val method: Method,
    private val path: Path<*>,
    private val id: String?,
    private val input: Part<I, InRequest>,
    internal val errors: Output<E>,
) {
    fun id(value: String) = ResponseStep(base, method, path, value, input, errors)

    internal fun <O> finish(output: Output<O>) = finish(output, errors)

    internal fun <T, O> finish(output: Output<O>, failures: Output<T>): Endpoint<I, T, O> {
        val result = endpoint(method, path, input, output, failures)
        return if (id == null) result else result.documented(id = id)
    }
}

fun <S : EndpointBase, F, I> S.request(method: Method, path: Captures<F, I>) =
    RequestStep(this, method, path, null, path::whole)

fun Endpoint.Companion.get() = Endpoint(Method.GET, "", case(Status.Ok))
fun <S : EndpointBase> S.get(path: String) = get(Path(path))
fun <S : EndpointBase, F, I> S.get(path: Captures<F, I>) = request(Method.GET, path)
inline fun <S : EndpointBase, F, I> S.get(build: PathDSL.() -> Captures<F, I>) = get(PathDSL.build())

@OptIn(ExperimentalTypeInference::class)
@OverloadResolutionByLambdaReturnType
@JvmName("getLiteral")
inline fun <S : EndpointBase> S.get(build: PathDSL.() -> String) = get(PathDSL.build())

fun <S : EndpointBase> S.post(path: String) = post(Path(path))
fun <S : EndpointBase, F, I> S.post(path: Captures<F, I>) = request(Method.POST, path)
inline fun <S : EndpointBase, F, I> S.post(build: PathDSL.() -> Captures<F, I>) = post(PathDSL.build())

@OptIn(ExperimentalTypeInference::class)
@OverloadResolutionByLambdaReturnType
@JvmName("postLiteral")
inline fun <S : EndpointBase> S.post(build: PathDSL.() -> String) = post(PathDSL.build())
