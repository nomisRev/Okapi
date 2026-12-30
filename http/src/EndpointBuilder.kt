package http

/** Marker for a declaration without authentication. */
data object PublicAccess

/** Authentication is declared before the operation's independent business errors. */
class SecurityStart<C> internal constructor(val security: Security<C, Security.Kind>, val scopes: Set<String>) {
    fun <A> errors(output: Output<A>): EndpointAccess<C, A> = EndpointAccess(security, scopes, output)
    inline fun <reified A : Status> errors(status: A): EndpointAccess<C, A> = errors(case(status))
}

/** A literal path has no input until [parameters] explicitly supplies one. */
class EndpointStart<K> internal constructor(access: K, method: Method, path: Path<*>, id: String? = null) :
    EndpointRequest<K, InputAbsent, Unit>(access, method, path, { constant(Unit) }, id) {
    override fun id(value: String): EndpointStart<K> = EndpointStart(access, method, path, value)
    fun <I> parameters(input: () -> Part<I, InRequest>): EndpointInput<K, I> =
        EndpointInput(access, method, path, input(), id)
}

/** [F] preserves the existing Path parameter-block meaning and [I] is the default capture input. */
class EndpointPath<K, in F, I> internal constructor(
    access: K, method: Method, internal val captures: Captures<F, I>, id: String? = null,
) : EndpointRequest<K, InputPresent, I>(access, method, captures, captures::whole, id) {
    override fun id(value: String): EndpointPath<K, F, I> = EndpointPath(access, method, captures, value)
}

@Suppress("UNCHECKED_CAST") // Path<F> supplies exactly the parameter function described by F.
fun <K, F : Function<Part<I, InRequest>>, I> EndpointPath<K, F, *>.parameters(input: F): EndpointInput<K, I> =
    EndpointInput(access, method, path, captures.input(input) as Part<I, InRequest>, id)

class EndpointInput<K, I> internal constructor(access: K, method: Method, path: Path<*>, input: Part<I, InRequest>, id: String?) :
    EndpointRequest<K, InputPresent, I>(access, method, path, { input }, id) {
    override fun id(value: String): EndpointInput<K, I> = EndpointInput(access, method, path, input(), value)
}

/** An unfinished request can take a reusable description of any length. Capacity is checked when finishing. */
open class EndpointRequest<K, S, I> internal constructor(
    access: K, method: Method, path: Path<*>, input: () -> Part<I, InRequest>, id: String?,
) : EndpointBuilder<K, S, I, NoErrors>(access, method, path, input, NoErrors, id) {
    fun <D : ErrorDescription> errors(description: D): EndpointBuilder<K, S, I, D> =
        EndpointBuilder(access, method, path, input, description, id)
}

/** A typed description is finished by generated returns overloads up to nine business errors. */
open class EndpointBuilder<K, S, I, D : ErrorDescription> internal constructor(
    internal val access: K,
    internal val method: Method,
    internal val path: Path<*>,
    internal val input: () -> Part<I, InRequest>,
    internal val description: D,
    internal val id: String?,
) {
    open fun id(value: String): EndpointBuilder<K, S, I, D> = EndpointBuilder(access, method, path, input, description, value)
    fun <E> errors(output: Output<E>): EndpointBuilder<K, S, I, ErrorMore<D, E>> =
        EndpointBuilder(access, method, path, input, description.errors(output), id)
    inline fun <reified E : Status> errors(status: E): EndpointBuilder<K, S, I, ErrorMore<D, E>> = errors(case(status))
}

/** Set the operation ID while retaining all existing metadata and examples. */
fun <I, E, O> Endpoint<I, E, O>.id(value: String): Endpoint<I, E, O> = documented(id = value)

@Deprecated(A_STATUS, level = DeprecationLevel.ERROR)
fun <K, S, I, D : ErrorDescription> EndpointBuilder<K, S, I, D>.returns(status: Int): Nothing = throw UnsupportedOperationException()

@Deprecated(A_STATUS, level = DeprecationLevel.ERROR)
fun <K, S, I, D : ErrorDescription> EndpointBuilder<K, S, I, D>.errors(status: Int): Nothing = throw UnsupportedOperationException()
