package http

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.recover
import kotlin.reflect.KProperty

// Two complete business outputs, each with its own Raise. Authentication remains separate.
fun <C, I, A, S, E> RequestStep<*, I, Authenticated<C, A>>.errors(
    shared: Output<S>, local: Output<E>,
): SplitStep<C, I, A, S, E> = SplitStep(errors(Combined(shared, local)))

class SplitStep<C, I, A, S, E> internal constructor(
    private val step: ResponseStep<I, Authenticated<C, A>, Either<S, E>>,
) {
    fun id(value: String) = SplitStep(step.id(value))
    fun returns(status: Status) = returns(case(status))
    fun <O> returns(output: Output<O>) = SplitEndpoint(step.returns(output))
}

class SplitEndpoint<C, I, A, S, E, O> internal constructor(
    private val base: AuthenticatedEndpoint<C, I, A, Either<S, E>, O>,
) {
    val operation get() = base.operation
    val security get() = base.security
    fun encode(input: I, credential: C) = base.encode(input, credential)

    fun requestExample(input: I, name: String = "default", accept: List<String> = []) =
        SplitEndpoint(base.requestExample(input, name, accept))

    fun responseExample(output: O, name: String = "default", accept: List<String> = []) =
        SplitEndpoint(base.responseExample(output, name, accept))

    fun example(input: I, output: O, name: String = "default") =
        SplitEndpoint(base.example(input, output, name))

    fun errorExample(error: E, name: String = "default", accept: List<String> = []) =
        SplitEndpoint(base.errorExample(Either.Right(error), name, accept))

    fun sharedErrorExample(error: S, name: String = "default", accept: List<String> = []) =
        SplitEndpoint(base.errorExample(Either.Left(error), name, accept))

    fun accessErrorExample(error: A, name: String = "default", accept: List<String> = []) =
        SplitEndpoint(base.accessErrorExample(error, name, accept))

    operator fun provideDelegate(owner: Any?, property: KProperty<*>) =
        SplitEndpoint(base.provideDelegate(owner, property))

    operator fun getValue(owner: Any?, property: KProperty<*>) = this

    fun <P> server(
        authentication: Authentication<C, P, A>,
        handler: suspend context(Raise<S>, Raise<E>) (P, I) -> O,
    ): Route = base.server(authentication) { principal, input ->
        split { shared, local -> handler(shared, local, principal, input) }
    }

    fun <P> server(
        binding: Propagating<C, P, A>,
        handler: suspend context(Raise<A>, Raise<S>, Raise<E>) (P, I) -> O,
    ): Route {
        val adapt: suspend (Raise<A>, Raise<Either<S, E>>, P, I) -> O = { access, errors, principal, input ->
            errors.split { shared, local -> handler(access, shared, local, principal, input) }
        }
        return base.server(binding, adapt)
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
