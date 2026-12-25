package observation

// The backend owns span completion. The same writer can target a builder or a running span.
interface Attributes {
    fun text(name: String, value: String)
    fun long(name: String, value: Long)
}

class Attribute internal constructor(internal val write: Attributes.() -> Unit)

class AttributeKey<T> private constructor(val name: String, internal val write: Attributes.(T) -> Unit) {
    companion object {
        fun string(name: String) = AttributeKey<String>(name) { text(name, it) }
        fun long(name: String) = AttributeKey<Long>(name) { long(name, it) }
    }

    operator fun invoke(value: T) = Attribute { write(value) }

    fun <A> from(read: (A) -> T): AttributeKey<A> = AttributeKey(name) { write(read(it)) }
}

operator fun <T> Attributes.set(key: AttributeKey<T>, value: T) = key.write(this, value)

// A causal reference can outlive the operation. It carries no span handle or coroutine.
interface SpanLink {
    object None : SpanLink
}

enum class SpanParent { Current, Root }

interface Tracer {
    suspend fun currentLink(): SpanLink

    suspend fun <A> span(
        name: String,
        parent: SpanParent,
        links: List<SpanLink>,
        attributes: Attributes.() -> Unit,
        block: suspend (Attributes) -> A,
    ): A

    object None : Tracer, Attributes {
        override suspend fun currentLink() = SpanLink.None
        override suspend fun <A> span(
            name: String,
            parent: SpanParent,
            links: List<SpanLink>,
            attributes: Attributes.() -> Unit,
            block: suspend (Attributes) -> A,
        ): A = block(this)

        override fun text(name: String, value: String) {}
        override fun long(name: String, value: Long) {}
    }
}

context(tracer: Tracer)
suspend fun currentSpanLink(): SpanLink = tracer.currentLink()

context(tracer: Tracer)
suspend fun <A> span(
    name: String,
    vararg attributes: Attribute,
    links: List<SpanLink> = [],
    block: suspend (Attributes) -> A,
): A = tracer.span(name, SpanParent.Current, links, { for (attribute in attributes) attribute.write(this) }, block)

context(tracer: Tracer)
suspend fun <A> rootSpan(
    name: String,
    vararg attributes: Attribute,
    links: List<SpanLink> = [],
    block: suspend (Attributes) -> A,
): A = tracer.span(name, SpanParent.Root, links, { for (attribute in attributes) attribute.write(this) }, block)

// A description knows what it will record before the operation starts.
class Span<A> private constructor(val name: String, val keys: List<AttributeKey<A>>) {
    companion object {
        operator fun invoke(name: String) = Span<Unit>(name, [])
        operator fun <A> invoke(name: String, first: AttributeKey<A>, vararg rest: AttributeKey<A>) =
            Span(name, buildList {
                add(first)
                addAll(rest)
            })
    }

    context(tracer: Tracer)
    suspend operator fun <R> invoke(
        value: A,
        links: List<SpanLink> = [],
        parent: SpanParent = SpanParent.Current,
        block: suspend () -> R,
    ): R = tracer.span(name, parent, links, { for (key in keys) this[key] = value }) { block() }
}

context(_: Tracer)
suspend operator fun <R> Span<Unit>.invoke(
    links: List<SpanLink> = [],
    parent: SpanParent = SpanParent.Current,
    block: suspend () -> R,
): R = invoke(Unit, links, parent, block)

// Descriptions are reusable across applications and tests. The meter owns all backend handles.
class Counter<A> private constructor(
    val name: String,
    val dimension: String?,
    val label: (A) -> String?,
) {
    companion object {
        operator fun invoke(name: String) = Counter<Unit>(name, null) { null }

        operator fun <E : Enum<E>> invoke(name: String, dimension: String) =
            Counter<E>(name, dimension) { it.name }
    }

    context(meter: Meter)
    fun increment(value: A) = meter.increment(this, value)
}

context(_: Meter)
fun Counter<Unit>.increment() = increment(Unit)

interface Meter {
    fun <A> increment(counter: Counter<A>, value: A)

    object None : Meter {
        override fun <A> increment(counter: Counter<A>, value: A) {}
    }
}
