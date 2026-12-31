package http

import arrow.core.raise.Raise

class AccessDenied<out A> internal constructor(val error: A)

// Keep the same signatures throughout the comparison. Kotlin expands this
// alias at the call site, so plain attempt can supply the context.
typealias Access<A> = Raise<AccessDenied<A>>

// Adapt existing server and compatibility helpers without changing the wire.
fun <A> Access(failures: Raise<A>): Access<A> = object : Raise<AccessDenied<A>> {
    override fun raise(r: AccessDenied<A>): Nothing = failures.raise(r.error)
}
