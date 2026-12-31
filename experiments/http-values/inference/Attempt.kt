package http

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either

// Keep access and shared failures outside the inner builder. Only the local
// error context is created here. No contexts are retained on the client.
context(access: Raise<A>, shared: Raise<S>)
suspend fun <A, S, E, I, O> (suspend context(Raise<A>, Raise<S>, Raise<E>) (I) -> O).attempt(
    input: I,
): Either<E, O> = either { this@attempt(access, shared, this, input) }

context(access: Raise<A>)
suspend fun <A, E, I, O> (suspend context(Raise<A>, Raise<E>) (I) -> O).attempt(
    input: I,
): Either<E, O> = either { this@attempt(access, this, input) }
