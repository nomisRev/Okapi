package http

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.recover
import arrow.core.raise.withError
import kotlin.reflect.KProperty

// Two complete business outputs, each with its own Raise. Authentication remains separate.
fun <C, I, A, S, E> RequestStep<*, I, Authenticated<C, A>>.errors(
    shared: Output<S>, local: Output<E>,
): SplitStep<C, I, A, S, E> = SplitStep(errors(
    Branches<Either<S, E>>(
        listOf(shared.transform({ Either.Left(it) }, { it.value }), local.transform({ Either.Right(it) }, { it.value })),
    ) { failure, accept ->
        when (failure) {
            is Either.Left -> shared.encode(failure.value, accept)
            is Either.Right -> local.encode(failure.value, accept)
        }
    }
))

class SplitStep<C, I, A, S, E> internal constructor(
    private val step: ResponseStep<I, Authenticated<C, A>, Either<S, E>>,
) {
    fun id(value: String) = SplitStep(step.id(value))
    fun <O> returns(output: Output<O>) = SplitEndpoint(step.returns(output))
}

class SplitEndpoint<C, I, A, S, E, O> internal constructor(
    private val base: AuthenticatedEndpoint<C, I, A, Either<S, E>, O>,
) {
    val operation get() = base.operation
    fun encode(input: I, credential: C) = base.encode(input, credential)

    operator fun provideDelegate(owner: Any?, property: KProperty<*>) =
        SplitEndpoint(base.provideDelegate(owner, property))

    operator fun getValue(owner: Any?, property: KProperty<*>) = this

    fun <P> server(
        authentication: Authentication<C, P, A>,
        handler: suspend context(Raise<S>, Raise<E>) (P, I) -> O,
    ): Route = base.server(authentication) { principal, input ->
        val parent = this
        parent.withError({ value: S -> Either.Left(value) }) {
            val shared = this
            parent.withError({ value: E -> Either.Right(value) }) {
                handler(shared, this, principal, input)
            }
        }
    }

    fun client(http: HttpClient): suspend context(Raise<A>, Raise<S>, Raise<E>) (I) -> O {
        val send = base.client(http)
        val call: suspend (Raise<A>, Raise<S>, Raise<E>, I) -> O = { access, shared, local, input ->
            recover({ send(access, this, input) }) { failure: Either<S, E> ->
                when (failure) {
                    is Either.Left -> shared.raise(failure.value)
                    is Either.Right -> local.raise(failure.value)
                }
            }
        }
        return call
    }
}
