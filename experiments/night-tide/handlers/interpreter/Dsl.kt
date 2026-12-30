package http.direct

import http.*

class SecurityStart<C> internal constructor(val security: Security<C, Security.Kind>, val scopes: Set<String>) {
    fun <A> errors(output: Output<A>) = Access(security, scopes, output)
    inline fun <reified A : Status> errors(status: A) = errors(case(status))
}
class Access<C, A> internal constructor(val security: Security<C, Security.Kind>, val scopes: Set<String>, val errors: Output<A>) {
    fun get(path: String) = Request<C, InputAbsent, Unit, A>(this, Method.GET, Path(path), constant(Unit), null)
    fun post(path: String) = Request<C, InputAbsent, Unit, A>(this, Method.POST, Path(path), constant(Unit), null)
    fun <F, I> post(build: PathDSL.() -> Captures<F, I>): Request<C, InputPresent, I, A> {
        val path = PathDSL.build()
        return Request(this, Method.POST, path, path.whole(), null)
    }
}
fun <C> http.Endpoint.Companion.secured(security: Security<C, Security.Kind>) = SecurityStart(security, emptySet())
fun <C> http.Endpoint.Companion.secured(security: Security<C, Security.Scoped>, scope: String, vararg scopes: String): SecurityStart<C> {
    val required: Set<String> = [scope]
    return SecurityStart(security, required + scopes)
}

class Request<C, S, I, A> internal constructor(
    internal val access: Access<C, A>, internal val method: Method, internal val path: Path<*>,
    internal val input: Part<I, InRequest>, internal val id: String?,
) {
    fun id(value: String) = Request<C, S, I, A>(access, method, path, input, value)
    fun <T> parameters(input: () -> Part<T, InRequest>) = Request<C, InputPresent, T, A>(access, method, path, input(), id)
    fun <D : ErrorDescription> errors(description: D) = Builder(this, description)
    fun <X> errors(output: Output<X>) = errors(http.errors(output))
    inline fun <reified X : Status> errors(status: X) = errors(case(status))
    fun <X, Y> errors(first: Output<X>, second: Output<Y>) = errors(http.errors(first, second))
    fun <X, Y, Z> errors(first: Output<X>, second: Output<Y>, third: Output<Z>) = errors(http.errors(first, second, third))
}
class Builder<C, S, I, A, D : ErrorDescription> internal constructor(internal val request: Request<C, S, I, A>, internal val description: D) {
    fun <X> errors(output: Output<X>) = Builder(request, description.errors(output))
    inline fun <reified X : Status> errors(status: X) = errors(case(status))
    fun <X, Y> errors(first: Output<X>, second: Output<Y>) = errors(first).errors(second)
}

/** Explicit import selects the experimental public builder without changing the controls. */
object Endpoint {
    fun <C> secured(security: Security<C, Security.Kind>) = SecurityStart(security, emptySet())
    fun <C> secured(security: Security<C, Security.Scoped>, scope: String, vararg scopes: String): SecurityStart<C> {
        val required: Set<String> = [scope]
        return SecurityStart(security, required + scopes)
    }
    fun get(path: String) = PublicRequest<InputAbsent, Unit>(Method.GET, Path(path), constant(Unit), null)
    fun post(path: String) = PublicRequest<InputAbsent, Unit>(Method.POST, Path(path), constant(Unit), null)
    fun <F, I> get(build: PathDSL.() -> Captures<F, I>): PublicRequest<InputPresent, I> {
        val path = PathDSL.build()
        return PublicRequest(Method.GET, path, path.whole(), null)
    }
    fun <F, I> post(build: PathDSL.() -> Captures<F, I>): PublicRequest<InputPresent, I> {
        val path = PathDSL.build()
        return PublicRequest(Method.POST, path, path.whole(), null)
    }
}

class PublicRequest<S, I> internal constructor(
    internal val method: Method, internal val path: Path<*>,
    internal val input: Part<I, InRequest>, internal val id: String?,
) {
    fun id(value: String) = PublicRequest<S, I>(method, path, input, value)
    fun <T> parameters(input: () -> Part<T, InRequest>) = PublicRequest<InputPresent, T>(method, path, input(), id)
    fun <D : ErrorDescription> errors(description: D) = PublicBuilder(this, description)
    fun <X> errors(output: Output<X>) = errors(http.errors(output))
    inline fun <reified X : Status> errors(status: X) = errors(case(status))
    fun <X, Y> errors(first: Output<X>, second: Output<Y>) = errors(http.errors(first, second))
    fun <X, Y, Z> errors(first: Output<X>, second: Output<Y>, third: Output<Z>) = errors(http.errors(first, second, third))
}
class PublicBuilder<S, I, D : ErrorDescription> internal constructor(internal val request: PublicRequest<S, I>, internal val description: D) {
    fun <X> errors(output: Output<X>) = PublicBuilder(request, description.errors(output))
    inline fun <reified X : Status> errors(status: X) = errors(case(status))
    fun <X, Y> errors(first: Output<X>, second: Output<Y>) = errors(first).errors(second)
}
