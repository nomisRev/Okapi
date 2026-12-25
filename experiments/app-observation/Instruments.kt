package observation

// The backend owns span completion. Code inside a span can only add attributes.
interface Span {
    fun text(name: String, value: String)
    fun long(name: String, value: Long)
}

class AttributeKey<T> private constructor(internal val write: Span.(T) -> Unit) {
    companion object {
        fun string(name: String) = AttributeKey<String> { text(name, it) }
        fun long(name: String) = AttributeKey<Long> { long(name, it) }
    }
}

operator fun <T> Span.set(key: AttributeKey<T>, value: T) = key.write(this, value)

interface Tracer {
    suspend fun <A> span(name: String, block: suspend (Span) -> A): A

    object None : Tracer, Span {
        override suspend fun <A> span(name: String, block: suspend (Span) -> A): A = block(this)
        override fun text(name: String, value: String) {}
        override fun long(name: String, value: Long) {}
    }
}

context(tracer: Tracer)
suspend fun <A> span(name: String, block: suspend (Span) -> A): A = tracer.span(name, block)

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
