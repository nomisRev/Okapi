package http

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either

// Only the HTTP interpreter can report a rejected credential through this context.
class Access<in A>(internal val failures: Raise<A>)

inline fun <A, O> eitherAccess(block: context(Access<A>) () -> O): Either<A, O> =
    either { block(Access(this)) }

// An ordinary extension reference has one fewer parameter than a contextual handler.
// The function overload takes precedence for lambdas.
fun interface OperationHandler<E, P, I, O> {
    suspend fun Raise<E>.run(principal: P, input: I): O
}

fun <C, P, I, A, E, O> AuthenticatedEndpoint<C, I, A, E, O>.server(
    authentication: Authentication<C, P, A>,
    handler: OperationHandler<E, P, I, O>,
): Route = server(authentication) { principal, input ->
    with(handler) { run(principal, input) }
}

// A split call must find one of each role. Domain helpers can still ask for Raise<S> and Raise<E>.
class Shared<in S>(failures: Raise<S>) : Raise<S> by failures
class Local<in E>(failures: Raise<E>) : Raise<E> by failures
