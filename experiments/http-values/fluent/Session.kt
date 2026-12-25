package http

import arrow.core.raise.Raise
import arrow.core.raise.recover
import kotlin.jvm.JvmName

abstract class AuthenticatedGroup<A> : Group()

@GeneratedApi
@JvmName("accessOnly")
fun <I, A, O> (suspend Raise<A>.(I) -> O).bindSession(denied: (A) -> Nothing): suspend (I) -> O =
    { input -> recover({ this@bindSession(this, input) }) { failure: A -> denied(failure) } }

@GeneratedApi
@JvmName("withLocalError")
fun <I, A, E, O> (suspend Raise<SecuredError<A, E>>.(I) -> O).bindSession(
    denied: (A) -> Nothing,
): suspend Raise<E>.(I) -> O = { input ->
    recover({ this@bindSession(this, input) }) { failure: SecuredError<A, E> ->
        when (failure) {
            is SecuredError.Access -> denied(failure.error)
            is SecuredError.Operation -> raise(failure.error)
        }
    }
}
