package observation

import arrow.core.raise.Raise
import arrow.core.raise.recover

context(outer: Raise<E>, tracer: Tracer)
suspend operator fun <I, E, O, R : O> FallibleSpan<I, E, O>.invoke(
    value: I,
    links: List<SpanLink> = [],
    parent: SpanParent = SpanParent.Current,
    block: suspend Raise<E>.() -> R,
): R = tracer.trace(span, value, parent, links, error) { report ->
    recover<E, R>({ block() }) { failure ->
        report(failure)
        outer.raise(failure)
    }
}

context(_: Raise<E>, _: Tracer)
suspend operator fun <E, O, R : O> FallibleSpan<Unit, E, O>.invoke(
    links: List<SpanLink> = [],
    parent: SpanParent = SpanParent.Current,
    block: suspend Raise<E>.() -> R,
): R = invoke(Unit, links, parent, block)
