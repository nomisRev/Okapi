package http

import kotlin.experimental.ExperimentalTypeInference
import kotlin.jvm.JvmName
import kotlin.reflect.KProperty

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

fun <I, O> RequestStep<*, I, Endpoint.Companion>.returns(output: Output<O>) = errors(Never).returns(output)
fun <I, E, O> ResponseStep<I, Endpoint.Companion, E>.returns(output: Output<O>) = finish(output)

fun <S : EndpointBase, F, I> S.request(method: Method, path: Captures<F, I>) =
    RequestStep(this, method, path, null, path::whole)

fun Endpoint.Companion.get() = Endpoint(Method.GET, "", case(Status.Ok))
fun <I, E, O> Endpoint<I, E, O>.id(value: String) = documented(id = value)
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

// A delegated value names the operation even without a group. A documented ID wins.
abstract class Group {
    private val entries = mutableListOf<Operation>()
    val operations: List<Operation> get() = entries.toList()

    internal fun add(operation: Operation) {
        entries.add(operation)
    }
}

operator fun <I, E, O> Endpoint<I, E, O>.provideDelegate(owner: Any?, property: KProperty<*>): Endpoint<I, E, O> {
    val named = if (documentation.id == null) documented(id = property.name) else this
    if (owner is Group) owner.add(named)
    return named
}

operator fun <I, E, O> Endpoint<I, E, O>.getValue(owner: Any?, property: KProperty<*>) = this

operator fun <G : Group> G.provideDelegate(owner: Group, property: KProperty<*>): G {
    operations.forEach(owner::add)
    return this
}

operator fun <G : Group> G.getValue(owner: Group, property: KProperty<*>) = this
