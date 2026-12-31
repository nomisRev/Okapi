package http

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.recover
import arrow.core.raise.withError
import kotlin.jvm.JvmName
import kotlin.reflect.KProperty

// The contract says which responses the checks can produce.
class Checked<C, A, M> internal constructor(
    internal val base: Authenticated<C, A>,
    internal val rejections: Output<M>,
) : EndpointBase

fun <C, A, M> Authenticated<C, A>.check(rejections: Output<M>): Checked<C, A, M> {
    require(!rejections.handlesMalformed) { "A check runs before input decoding." }
    return Checked(this, rejections)
}

class CheckedEndpoint<C, I, A, M, E, O> internal constructor(
    internal val wire: Secured<C, I, Either<A, Either<M, E>>, O>,
) {
    val operation: Operation get() = wire
    fun encode(input: I, credential: C) = wire.encode(input, credential)

    operator fun provideDelegate(owner: Any?, property: KProperty<*>): CheckedEndpoint<C, I, A, M, E, O> {
        val named = if (wire.documentation.id == null) CheckedEndpoint(wire.documented(id = property.name)) else this
        if (owner is Group) owner.add(named.operation)
        return named
    }

    operator fun getValue(owner: Any?, property: KProperty<*>) = this
}

@JvmName("checkedWithLocalErrors")
fun <C, I, A, M, E, O> ResponseStep<I, Checked<C, A, M>, E>.returns(output: Output<O>): CheckedEndpoint<C, I, A, M, E, O> {
    val failures = Combined(base.base.errors, Combined(base.rejections, errors))
    return CheckedEndpoint(finish(output, failures).secured(base.base.security))
}

@JvmName("checkedWithoutLocalErrors")
fun <C, I, A, M, O> RequestStep<*, I, Checked<C, A, M>>.returns(output: Output<O>) =
    errors(Never).returns(output)

// Checks see the principal, never the body or a continuation.
typealias Check<P, M> = suspend Raise<M>.(P) -> Unit

class CheckedUsers<C, P, A, out M> internal constructor(
    internal val users: Authentication<C, P, A>,
    internal val check: Check<P, M>,
)

fun <C, P, A, M> Authentication<C, P, A>.check(first: Check<P, M>, vararg rest: Check<P, M>) =
    CheckedUsers(this) { principal ->
        first(principal)
        for (next in rest) next(principal)
    }

fun <C, P, I, A, M, E, O> CheckedEndpoint<C, I, A, M, E, O>.server(
    users: CheckedUsers<C, P, A, M>,
    handler: suspend Raise<E>.(P, I) -> O,
): Route {
    val authentication: Authentication<C, P, Either<A, Either<M, E>>> =
        users.users.mapFailure { Either.Left(it) }
    val receive = wire.endpoint.input.receiver()
    return wire.route(authentication) { principal, message ->
        withError({ rejection: M -> Either.Right(Either.Left(rejection)) }) {
            users.check(this, principal)
        }
        val input = receive(message)
        withError({ error: E -> Either.Right(Either.Right(error)) }) {
            handler(principal, input)
        }
    }
}

private suspend fun <C, I, A, M, E, O> CheckedEndpoint<C, I, A, M, E, O>.call(
    http: HttpClient, input: I, access: Raise<A>, check: Raise<M>, local: Raise<E>,
): O = recover({ context(http) { wire(input) } }) { failure: Either<A, Either<M, E>> ->
    when (failure) {
        is Either.Left -> access.raise(failure.value)
        is Either.Right -> when (val reason = failure.value) {
            is Either.Left -> check.raise(reason.value)
            is Either.Right -> local.raise(reason.value)
        }
    }
}

fun <C, I, A, M, E, O> CheckedEndpoint<C, I, A, M, E, O>.client(
    http: HttpClient,
): suspend context(Raise<A>, Raise<M>, Raise<E>) (I) -> O {
    val bound: suspend (Raise<A>, Raise<M>, Raise<E>, I) -> O =
        { access, check, local, input -> call(http, input, access, check, local) }
    return bound
}

@JvmName("checkedClientWithoutLocalErrors")
fun <C, I, A, M, O> CheckedEndpoint<C, I, A, M, Nothing, O>.client(
    http: HttpClient,
): suspend context(Raise<A>, Raise<M>) (I) -> O {
    val bound: suspend (Raise<A>, Raise<M>, I) -> O =
        { access, check, input -> call(http, input, access, check, access) }
    return bound
}
