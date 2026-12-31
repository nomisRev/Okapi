package http

import arrow.core.Either
import arrow.core.raise.Raise
import arrow.core.raise.recover
import arrow.core.raise.withError
import kotlin.jvm.JvmName
import kotlin.reflect.KProperty

class SecurityStep<C> internal constructor(private val security: Security<C, Security.Kind>) {
    fun <A> errors(errors: Output<A>) = Authenticated(security, errors)
}

class Authenticated<C, A> internal constructor(
    internal val security: Security<C, Security.Kind>,
    internal val errors: Output<A>,
) : EndpointBase

fun <C> Endpoint.Companion.secured(security: Security<C, Security.Kind>) = SecurityStep(security)

abstract class AuthenticatedGroup<A> : Group()

class AuthenticatedEndpoint<C, I, A, E, O> internal constructor(
    val accessErrors: Output<A>,
    val errors: Output<E>,
    internal val wire: Secured<C, I, Either<A, E>, O>,
) {
    val operation: Operation get() = wire
    val documentation get() = wire.documentation
    fun encode(input: I, credential: C) = wire.encode(input, credential)

    operator fun provideDelegate(owner: Any?, property: KProperty<*>): AuthenticatedEndpoint<C, I, A, E, O> {
        val named = if (documentation.id == null) {
            AuthenticatedEndpoint(accessErrors, errors, wire.documented(id = property.name))
        } else this
        if (owner is Group) owner.add(named.operation)
        return named
    }

    operator fun getValue(owner: Any?, property: KProperty<*>) = this
}

@JvmName("returnsWithAccessErrors")
fun <C, A, I, O> RequestStep<*, I, Authenticated<C, A>>.returns(output: Output<O>) =
    errors(Never).returns(output)

@JvmName("returnsWithBothErrors")
fun <C, A, I, E, O> ResponseStep<I, Authenticated<C, A>, E>.returns(output: Output<O>) =
    AuthenticatedEndpoint(base.errors, errors, finish(output, Combined(base.errors, errors)).secured(base.security))

// Keep the original codecs, descriptions and negotiation. The tag is local to Kotlin.
private class Combined<A, E>(val access: Output<A>, val local: Output<E>) : Output<Either<A, E>>() {
    override val cases = access.cases + local.cases

    init {
        val both = access.statuses intersect local.statuses
        check(both.isEmpty()) { "Authentication and operation both declare $both. A client cannot distinguish them." }
        check(!access.handlesMalformed || !local.handlesMalformed) { "Two answers for malformed requests." }
    }

    override val unreadable: ((List<Problem>) -> Either<A, E>)? =
        access.unreadable?.let { read -> { problems -> Either.Left(read(problems)) } }
            ?: local.unreadable?.let { read -> { problems -> Either.Right(read(problems)) } }

    override fun encode(value: Either<A, E>, accept: List<String>): Response = when (value) {
        is Either.Left -> access.encode(value.value, accept)
        is Either.Right -> local.encode(value.value, accept)
    }

    override fun decoder(status: Status): (suspend (Response) -> Either<A, E>)? {
        access.decoder(status)?.let { decode -> return { Either.Left(decode(it)) } }
        local.decoder(status)?.let { decode -> return { Either.Right(decode(it)) } }
        return null
    }
}

// Adapt the callbacks once when binding a route. The existing security implementation
// still verifies credentials and controls when to read the input and send challenges.
private fun <C, P, A, B> Authentication<C, P, A>.mapFailure(f: (A) -> B): Authentication<C, P, B> {
    val auth = this as Verifying<C, P, A>
    return Verifying(
        security = security,
        unauthenticated = auth.unauthenticated?.let { missing -> { f(withError(f) { missing() }) } },
        granted = auth.granted,
        insufficient = auth.insufficient?.let { reject -> { scopes -> f(withError(f) { reject(scopes) }) } },
        login = auth.login,
        insufficientLogin = auth.insufficientLogin?.let { reject -> { step -> f(withError(f) { reject(step) }) } },
        verify = { credential -> withError(f) { auth.verify(this, credential) } },
        verified = auth.verified?.let { verify -> { credential -> withError(f) { verify(credential) } } },
        bound = auth.bound?.let { verify -> { credential -> withError(f) { verify(credential) } } },
    )
}

@JvmName("serverWithBothErrors")
fun <C, P, I, A, E, O> AuthenticatedEndpoint<C, I, A, E, O>.server(
    authentication: Authentication<C, P, A>,
    handler: suspend Raise<E>.(P, I) -> O,
): Route {
    val access: Authentication<C, P, Either<A, E>> = authentication.mapFailure { Either.Left(it) }
    return wire.server(access) { principal, input ->
        withError({ error: E -> Either.Right(error) }) { handler(principal, input) }
    }
}

@JvmName("serverWithBothErrorsOfUnit")
fun <C, P, A, E, O> AuthenticatedEndpoint<C, Unit, A, E, O>.server(
    authentication: Authentication<C, P, A>,
    handler: suspend Raise<E>.(P) -> O,
): Route = server(authentication) { principal, _ -> handler(principal) }

// Adapt to the single error slot of the existing HTTP interpreter only at the boundary.
private suspend fun <C, I, A, E, O, B> AuthenticatedEndpoint<C, I, A, E, O>.call(
    http: HttpClient, input: I, mapAccess: (A) -> B, access: Raise<B>, operation: Raise<E>,
): O = recover({ context(http) { wire(input) } }) { failure: Either<A, E> ->
    when (failure) {
        is Either.Left -> access.raise(mapAccess(failure.value))
        is Either.Right -> operation.raise(failure.value)
    }
}

fun <C, I, A, E, O, B> AuthenticatedEndpoint<C, I, A, E, O>.client(
    http: HttpClient, mapAccess: (A) -> B,
): suspend context(Raise<B>, Raise<E>) (I) -> O {
    val invoke: suspend (Raise<B>, Raise<E>, I) -> O = { access, operation, input ->
        call(http, input, mapAccess, access, operation)
    }
    return invoke
}

// Any Raise could supply Raise<Nothing>. With two in scope that would be ambiguous.
@JvmName("accessOnlyClient")
fun <C, I, A, O, B> AuthenticatedEndpoint<C, I, A, Nothing, O>.client(
    http: HttpClient, mapAccess: (A) -> B,
): suspend context(Raise<B>) (I) -> O {
    val invoke: suspend (Raise<B>, I) -> O = { access, input ->
        call(http, input, mapAccess, access, access)
    }
    return invoke
}

fun <C, I, A, E, O> AuthenticatedEndpoint<C, I, A, E, O>.client(http: HttpClient) = client(http) { it }

@JvmName("accessOnlyClient")
fun <C, I, A, O> AuthenticatedEndpoint<C, I, A, Nothing, O>.client(http: HttpClient) = client(http) { it }
