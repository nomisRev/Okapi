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

fun interface Counter {
    fun increment()
}

fun interface LabeledCounter<E : Enum<E>> {
    fun increment(value: E)
}

interface Meter {
    fun counter(name: String): Counter
    fun <E : Enum<E>> counter(name: String, dimension: String): LabeledCounter<E>

    object None : Meter, Counter {
        override fun counter(name: String) = this
        override fun <E : Enum<E>> counter(name: String, dimension: String) = LabeledCounter<E> { }
        override fun increment() {}
    }
}
