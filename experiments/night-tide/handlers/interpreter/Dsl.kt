package http.direct

import http.*

class SecurityStart<C> internal constructor(val security: Security<C, Security.Kind>, val scopes: Set<String>) {
    fun <A> errors(output: Output<A>) = Access(security, scopes, output)
    inline fun <reified A : Status> errors(status: A) = errors(case(status))
}
class Access<C, A> internal constructor(val security: Security<C, Security.Kind>, val scopes: Set<String>, val errors: Output<A>) {
    fun post(path: String) = Request(this, Method.POST, Path(path), constant(Unit), null)
    fun <F, I> post(build: PathDSL.() -> Captures<F, I>): Request<C, I, A> {
        val path = PathDSL.build()
        return Request(this, Method.POST, path, path.whole(), null)
    }
}
fun <C> Endpoint.Companion.secured(security: Security<C, Security.Kind>) = SecurityStart(security, emptySet())
fun <C> Endpoint.Companion.secured(security: Security<C, Security.Scoped>, scope: String, vararg scopes: String): SecurityStart<C> {
    val required: Set<String> = [scope]
    return SecurityStart(security, required + scopes)
}

class Request<C, I, A> internal constructor(
    internal val access: Access<C, A>, internal val method: Method, internal val path: Path<*>,
    internal val input: Part<I, InRequest>, internal val id: String?,
) {
    fun id(value: String) = Request(access, method, path, input, value)
    fun <T> parameters(input: () -> Part<T, InRequest>) = Request(access, method, path, input(), id)
    fun <D : ErrorDescription> errors(description: D) = Builder(this, description)
    fun <X> errors(output: Output<X>) = errors(http.errors(output))
    inline fun <reified X : Status> errors(status: X) = errors(case(status))
    fun <X, Y> errors(first: Output<X>, second: Output<Y>) = errors(http.errors(first, second))
    fun <X, Y, Z> errors(first: Output<X>, second: Output<Y>, third: Output<Z>) = errors(http.errors(first, second, third))
}
class Builder<C, I, A, D : ErrorDescription> internal constructor(internal val request: Request<C, I, A>, internal val description: D) {
    fun <X> errors(output: Output<X>) = Builder(request, description.errors(output))
    inline fun <reified X : Status> errors(status: X) = errors(case(status))
    fun <X, Y> errors(first: Output<X>, second: Output<Y>) = errors(first).errors(second)
}

fun <C, I, A, X, Y, Z, O> Builder<C, I, A, ErrorMore<ErrorMore<ErrorOne<X>, Y>, Z>>.returns(output: Output<O>): DirectEndpoint<C, I, A, X, Y, Z, O> {
    val a = request.access
    val x = description.previous.previous.output
    val y = description.previous.output
    val z = description.output
    val failures = DirectFailures(a.errors, [a.errors, x, y, z])
    val endpoint = endpoint(request.method, request.path, request.input, Encoded(output), failures, request.id)
    return DirectEndpoint(Secured(a.security, a.scopes, endpoint), a.errors, x, y, z, output)
}
inline fun <C, I, A, X, Y, Z, reified O : Status> Builder<C, I, A, ErrorMore<ErrorMore<ErrorOne<X>, Y>, Z>>.returns(status: O) =
    returns(case(status))
