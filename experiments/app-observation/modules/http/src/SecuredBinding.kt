package http

import arrow.core.raise.Raise
import kotlin.jvm.JvmName
import kotlinx.coroutines.flow.Flow

// Call through Secured.invoke, including the credential's own sending policy.
// Missing credentials are diagnosed at call time just like a direct call.
@GeneratedApi
fun <C, I, E, O> Secured<C, I, E, O>.bindSecured(http: HttpClient): suspend Raise<E>.(I) -> O =
    { input -> context(http) { this@bindSecured(input) } }

@GeneratedApi
@JvmName("bindSecuredUnit")
fun <C, E, O> Secured<C, Unit, E, O>.bindSecured(http: HttpClient): suspend Raise<E>.() -> O =
    { context(http) { this@bindSecured() } }

class SecuredStream<C, I, E, O> internal constructor(
    private val endpoint: Secured<C, I, E, O>,
    private val http: HttpClient,
) {
    context(_: Raise<E>)
    suspend operator fun <R> invoke(input: I, read: suspend (O) -> R): R =
        context(http) { endpoint(input, read) }
}

context(_: Raise<E>)
suspend operator fun <C, E, O, R> SecuredStream<C, Unit, E, O>.invoke(read: suspend (O) -> R): R =
    invoke(Unit, read)

@GeneratedApi
@JvmName("bindSecuredStream")
fun <C, I, E, A> Secured<C, I, E, Flow<A>>.bindSecured(http: HttpClient) = SecuredStream(this, http)

@GeneratedApi
@JvmName("bindSecuredUnitStream")
fun <C, E, A> Secured<C, Unit, E, Flow<A>>.bindSecured(http: HttpClient) = SecuredStream(this, http)
