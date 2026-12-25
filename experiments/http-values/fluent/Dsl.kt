package http

import kotlin.reflect.KProperty

// Capture F until parameters supplies its lambda. Only construct the default input if needed.
class RequestStep<in F, I> internal constructor(
    internal val method: Method,
    internal val path: Captures<F, I>,
) {
    fun <E> errors(output: Output<E>) = ResponseStep(method, path, path.whole(), output)
    fun <O> returns(output: Output<O>) = endpoint(method, path, path.whole(), output, Never)
}

@Suppress("UNCHECKED_CAST") // As in Endpoint, F returns Part<I, InRequest>.
fun <F : Function<Part<I, InRequest>>, I> RequestStep<F, *>.parameters(block: F) =
    InputStep(method, path, path.input(block) as Part<I, InRequest>)

class InputStep<I> internal constructor(
    private val method: Method,
    private val path: Path<*>,
    private val input: Part<I, InRequest>,
) {
    fun <E> errors(output: Output<E>) = ResponseStep(method, path, input, output)
    fun <O> returns(output: Output<O>) = endpoint(method, path, input, output, Never)
}

class ResponseStep<I, E> internal constructor(
    private val method: Method,
    private val path: Path<*>,
    private val input: Part<I, InRequest>,
    private val errors: Output<E>,
) {
    fun <O> returns(output: Output<O>) = endpoint(method, path, input, output, errors)
}

fun <F, I> Endpoint.Companion.request(method: Method, path: Captures<F, I>) = RequestStep(method, path)

fun Endpoint.Companion.get() = Endpoint(Method.GET, "", case(Status.Ok))
fun Endpoint.Companion.get(path: String) = get(Path(path))
fun <F, I> Endpoint.Companion.get(path: Captures<F, I>) = request(Method.GET, path)
inline fun <F, I> Endpoint.Companion.get(build: PathDSL.() -> Captures<F, I>) = get(PathDSL.build())

fun Endpoint.Companion.post(path: String) = post(Path(path))
fun <F, I> Endpoint.Companion.post(path: Captures<F, I>) = request(Method.POST, path)
inline fun <F, I> Endpoint.Companion.post(build: PathDSL.() -> Captures<F, I>) = post(PathDSL.build())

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
