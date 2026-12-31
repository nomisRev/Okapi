package http

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.either
import arrow.core.raise.recover
import kotlin.jvm.JvmName
import kotlin.reflect.KProperty

// Reuse the normal contract, codecs, documentation and auth checks underneath.
// The wrapper gives the multiple-Raise server overloads their own receiver.
// The arity marker keeps a pair with an Either-valued output distinct from a triple.
object Two
object Three

@PublishedApi internal fun <T> pair(value: T) = Choices<T, Two>(value)
@PublishedApi internal fun <T> triple(value: T) = Choices<T, Three>(value)
class Choices<T, N> @PublishedApi internal constructor(val base: T) {
    internal fun <U> rebuild(value: U) = Choices<U, N>(value)
    operator fun getValue(owner: Any?, property: KProperty<*>) = this
}

@PublishedApi
internal fun <X, Y> combine(first: Output<X>, second: Output<Y>): Output<Either<X, Y>> =
    Combined(first, second)

inline fun <I, reified X : Status, reified Y : Status>
    EndpointInput<I>.errors(first: X, second: Y) =
        pair(errors(combine(exact(first), exact(second))))

inline fun <I, reified X : Status, reified Y : Status, reified Z : Status>
    EndpointInput<I>.errors(first: X, second: Y, third: Z) =
        triple(errors(combine(exact(first), combine(exact(second), exact(third)))))

inline fun <C, I, A, reified X : Status, reified Y : Status>
    RequestStep<*, I, Authenticated<C, A>>.errors(first: X, second: Y) =
        pair(errors(combine(exact(first), exact(second))))

inline fun <C, I, A, reified X : Status, reified Y : Status, reified Z : Status>
    RequestStep<*, I, Authenticated<C, A>>.errors(first: X, second: Y, third: Z) =
        triple(errors(combine(exact(first), combine(exact(second), exact(third)))))

fun <N, I, E, O> Choices<EndpointBuilder<I, E>, N>.returns(output: Output<O>) = rebuild(base.returns(output))
fun <N, I, E> Choices<EndpointBuilder<I, E>, N>.returns(status: Status) = returns(case(status))

@JvmName("returnsWithAccess")
fun <N, C, I, A, E, O> Choices<ResponseStep<I, Authenticated<C, A>, E>, N>.returns(output: Output<O>) =
    rebuild(base.returns(output))

@JvmName("returnsWithAccess")
fun <N, C, I, A, E> Choices<ResponseStep<I, Authenticated<C, A>, E>, N>.returns(status: Status) = returns(case(status))

fun <N, I, E, O> Choices<Endpoint<I, E, O>, N>.encode(input: I) = base.encode(input)
fun <N, C, I, A, E, O> Choices<AuthenticatedEndpoint<C, I, A, E, O>, N>.encode(input: I, credential: C) =
    base.encode(input, credential)

operator fun <N, I, E, O> Choices<Endpoint<I, E, O>, N>.provideDelegate(owner: Any?, property: KProperty<*>) =
    rebuild(base.provideDelegate(owner, property))

@JvmName("provideWithAccess")
operator fun <N, C, I, A, E, O> Choices<AuthenticatedEndpoint<C, I, A, E, O>, N>.provideDelegate(owner: Any?, property: KProperty<*>) =
    rebuild(base.provideDelegate(owner, property))

fun <I, X, Y, O> Choices<Endpoint<I, Either<X, Y>, O>, Two>.server(
    handler: suspend context(Raise<X>, Raise<Y>) (I) -> O,
) = base.server { input -> split { x, y -> handler(x, y, input) } }

@JvmName("serverThree")
fun <I, X : Status, Y : Status, Z : Status, O> Choices<Endpoint<I, Either<X, Either<Y, Z>>, O>, Three>.server(
    handler: suspend context(Raise<X>, Raise<Y>, Raise<Z>) (I) -> O,
) = base.server { input -> split { x, rest -> rest.split { y, z -> handler(x, y, z, input) } } }

fun <C, P, I, A, X, Y, O> Choices<AuthenticatedEndpoint<C, I, A, Either<X, Y>, O>, Two>.server(
    auth: Authentication<C, P, A>,
    handler: suspend context(Access<A>, Raise<X>, Raise<Y>) (P, I) -> O,
): Route {
    val invoke: suspend (Access<A>, Raise<Either<X, Y>>, P, I) -> O = { access, errors, p, i ->
        errors.split { x, y -> handler(access, x, y, p, i) }
    }
    return base.server(auth, invoke)
}

@JvmName("serverThreeWithAccess")
fun <C, P, I, A, X : Status, Y : Status, Z : Status, O>
    Choices<AuthenticatedEndpoint<C, I, A, Either<X, Either<Y, Z>>, O>, Three>.server(
        auth: Authentication<C, P, A>,
        handler: suspend context(Access<A>, Raise<X>, Raise<Y>, Raise<Z>) (P, I) -> O,
    ): Route {
    val invoke: suspend (Access<A>, Raise<Either<X, Either<Y, Z>>>, P, I) -> O = { access, errors, p, i ->
        errors.split { x, rest -> rest.split { y, z -> handler(access, x, y, z, p, i) } }
    }
    return base.server(auth, invoke)
}

private fun <X, Y> Either<X, Y>.sendTo(x: Raise<X>, y: Raise<Y>): Nothing = when (this) {
    is Either.Left -> x.raise(value)
    is Either.Right -> y.raise(value)
}

private fun <X, Y, Z> Either<X, Either<Y, Z>>.sendTo(x: Raise<X>, y: Raise<Y>, z: Raise<Z>): Nothing =
    when (this) {
        is Either.Left -> x.raise(value)
        is Either.Right -> value.sendTo(y, z)
    }

fun <I, X, Y, O> Choices<Endpoint<I, Either<X, Y>, O>, Two>.client(
    http: HttpClient,
): suspend context(Raise<X>, Raise<Y>) (I) -> O {
    val call = base.client(http)
    val invoke: suspend (Raise<X>, Raise<Y>, I) -> O = { x, y, i ->
        recover({ call(i) }) { failure: Either<X, Y> -> failure.sendTo(x, y) }
    }
    return invoke
}

@JvmName("clientThree")
fun <I, X : Status, Y : Status, Z : Status, O> Choices<Endpoint<I, Either<X, Either<Y, Z>>, O>, Three>.client(
    http: HttpClient,
): suspend context(Raise<X>, Raise<Y>, Raise<Z>) (I) -> O {
    val call = base.client(http)
    val invoke: suspend (Raise<X>, Raise<Y>, Raise<Z>, I) -> O = { x, y, z, i ->
        recover({ call(i) }) { failure: Either<X, Either<Y, Z>> -> failure.sendTo(x, y, z) }
    }
    return invoke
}

@JvmName("clientWithAccess")
fun <C, I, A, X, Y, O> Choices<AuthenticatedEndpoint<C, I, A, Either<X, Y>, O>, Two>.client(
    http: HttpClient,
): suspend context(Access<A>, Raise<X>, Raise<Y>) (I) -> O {
    val call = base.client(http)
    val invoke: suspend (Access<A>, Raise<X>, Raise<Y>, I) -> O = { access, x, y, i ->
        recover({ call(access, this, i) }) { failure: Either<X, Y> -> failure.sendTo(x, y) }
    }
    return invoke
}

@JvmName("clientThreeWithAccess")
fun <C, I, A, X : Status, Y : Status, Z : Status, O>
    Choices<AuthenticatedEndpoint<C, I, A, Either<X, Either<Y, Z>>, O>, Three>.client(
        http: HttpClient,
    ): suspend context(Access<A>, Raise<X>, Raise<Y>, Raise<Z>) (I) -> O {
    val call = base.client(http)
    val invoke: suspend (Access<A>, Raise<X>, Raise<Y>, Raise<Z>, I) -> O = { access, x, y, z, i ->
        recover({ call(access, this, i) }) { failure: Either<X, Either<Y, Z>> -> failure.sendTo(x, y, z) }
    }
    return invoke
}

// Recovery is chosen by the caller. The contract does not assign meaning to list order.
inline fun <reified S : Status, O> attempt(status: S, block: context(Raise<S>) () -> O): Either<S, O> {
    require(S::class != Status::class && S::class == status::class)
    return either<S, O> { block(this) }.also { if (it is Either.Left) require(it.value === status) }
}

@JvmName("clientTwoNoInput")
fun <X, Y, O> Choices<Endpoint<Unit, Either<X, Y>, O>, Two>.client(
    http: HttpClient,
): suspend context(Raise<X>, Raise<Y>) () -> O {
    val call = base.client(http)
    val invoke: suspend (Raise<X>, Raise<Y>) -> O = { x, y ->
        recover({ call() }) { failure: Either<X, Y> -> failure.sendTo(x, y) }
    }
    return invoke
}

@JvmName("clientThreeNoInput")
fun <X : Status, Y : Status, Z : Status, O> Choices<Endpoint<Unit, Either<X, Either<Y, Z>>, O>, Three>.client(
    http: HttpClient,
): suspend context(Raise<X>, Raise<Y>, Raise<Z>) () -> O {
    val call = base.client(http)
    val invoke: suspend (Raise<X>, Raise<Y>, Raise<Z>) -> O = { x, y, z ->
        recover({ call() }) { failure: Either<X, Either<Y, Z>> -> failure.sendTo(x, y, z) }
    }
    return invoke
}

@JvmName("serverTwoNoInputWithAccess")
fun <C, P, A, X, Y, O> Choices<AuthenticatedEndpoint<C, Unit, A, Either<X, Y>, O>, Two>.server(
    auth: Authentication<C, P, A>,
    handler: suspend context(Access<A>, Raise<X>, Raise<Y>) (P) -> O,
) = server(auth) { principal, _ -> handler(principal) }

@JvmName("serverThreeNoInputWithAccess")
fun <C, P, A, X : Status, Y : Status, Z : Status, O>
    Choices<AuthenticatedEndpoint<C, Unit, A, Either<X, Either<Y, Z>>, O>, Three>.server(
        auth: Authentication<C, P, A>,
        handler: suspend context(Access<A>, Raise<X>, Raise<Y>, Raise<Z>) (P) -> O,
    ) = server(auth) { principal, _ -> handler(principal) }

@JvmName("clientTwoNoInputWithAccess")
fun <C, A, X, Y, O>
    Choices<AuthenticatedEndpoint<C, Unit, A, Either<X, Y>, O>, Two>.client(
        http: HttpClient,
    ): suspend context(Access<A>, Raise<X>, Raise<Y>) () -> O {
    val call = base.client(http)
    val invoke: suspend (Access<A>, Raise<X>, Raise<Y>) -> O = { access, x, y ->
        recover({ call(access, this, Unit) }) { failure: Either<X, Y> -> failure.sendTo(x, y) }
    }
    return invoke
}

@JvmName("clientThreeNoInputWithAccess")
fun <C, A, X : Status, Y : Status, Z : Status, O>
    Choices<AuthenticatedEndpoint<C, Unit, A, Either<X, Either<Y, Z>>, O>, Three>.client(
        http: HttpClient,
    ): suspend context(Access<A>, Raise<X>, Raise<Y>, Raise<Z>) () -> O {
    val call = base.client(http)
    val invoke: suspend (Access<A>, Raise<X>, Raise<Y>, Raise<Z>) -> O = { access, x, y, z ->
        recover({ call(access, this, Unit) }) { failure: Either<X, Either<Y, Z>> -> failure.sendTo(x, y, z) }
    }
    return invoke
}
