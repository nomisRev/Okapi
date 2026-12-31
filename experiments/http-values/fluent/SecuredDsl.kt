package http

import arrow.core.raise.Raise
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

// Without a local error the type of the shared errors survives unchanged.
@JvmName("returnsWithAccessErrors")
fun <C, A, I, O> RequestStep<*, I, Authenticated<C, A>>.returns(output: Output<O>) =
    errors(base.errors).finish(output).secured(base.security)

@JvmName("returnsWithBothErrors")
fun <C, A, I, E, O> ResponseStep<I, Authenticated<C, A>, E>.returns(output: Output<O>) =
    finish(output, Combined(base.errors, errors)).secured(base.security)

sealed interface SecuredError<out A, out E> {
    data class Access<A>(val error: A) : SecuredError<A, Nothing>
    data class Operation<E>(val error: E) : SecuredError<Nothing, E>
}

// Keep the original codecs, descriptions and negotiation. The tag is local to Kotlin.
private class Combined<A, E>(val access: Output<A>, val local: Output<E>) : Output<SecuredError<A, E>>() {
    override val cases = access.cases + local.cases

    init {
        val both = access.statuses intersect local.statuses
        check(both.isEmpty()) { "Authentication and operation both declare $both. A client cannot distinguish them." }
        check(!access.handlesMalformed || !local.handlesMalformed) { "Two answers for malformed requests." }
    }

    override val unreadable: ((List<Problem>) -> SecuredError<A, E>)? =
        access.unreadable?.let { read -> { problems -> SecuredError.Access(read(problems)) } }
            ?: local.unreadable?.let { read -> { problems -> SecuredError.Operation(read(problems)) } }

    override fun select(value: SecuredError<A, E>): Case<SecuredError<A, E>> = when (value) {
        is SecuredError.Access -> access.select(value.error).transform({ SecuredError.Access(it) }, {
            require(it is SecuredError.Access)
            it.error
        })
        is SecuredError.Operation -> local.select(value.error).transform({ SecuredError.Operation(it) }, {
            require(it is SecuredError.Operation)
            it.error
        })
    }

    override fun encode(value: SecuredError<A, E>, accept: List<String>): Response = when (value) {
        is SecuredError.Access -> access.encode(value.error, accept)
        is SecuredError.Operation -> local.encode(value.error, accept)
    }

    override fun decoder(status: Status): (suspend (Response) -> SecuredError<A, E>)? {
        access.decoder(status)?.let { decode -> return { SecuredError.Access(decode(it)) } }
        local.decoder(status)?.let { decode -> return { SecuredError.Operation(decode(it)) } }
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
fun <C, P, I, A, E, O> Secured<C, I, SecuredError<A, E>, O>.server(
    authentication: Authentication<C, P, A>,
    handler: suspend Raise<E>.(P, I) -> O,
): Route {
    val access: Authentication<C, P, SecuredError<A, E>> = authentication.mapFailure { SecuredError.Access(it) }
    return server(access) { principal, input ->
        withError({ error: E -> SecuredError.Operation(error) }) { handler(principal, input) }
    }
}

@JvmName("serverWithBothErrorsOfUnit")
fun <C, P, A, E, O> Secured<C, Unit, SecuredError<A, E>, O>.server(
    authentication: Authentication<C, P, A>,
    handler: suspend Raise<E>.(P) -> O,
): Route = server(authentication) { principal, _ -> handler(principal) }

operator fun <C, I, E, O> Secured<C, I, E, O>.provideDelegate(owner: Any?, property: KProperty<*>): Secured<C, I, E, O> {
    val named = if (documentation.id == null) documented(id = property.name) else this
    if (owner is Group) owner.add(named)
    return named
}

operator fun <C, I, E, O> Secured<C, I, E, O>.getValue(owner: Any?, property: KProperty<*>) = this
