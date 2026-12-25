package observation

/** Only the backend needs a writer. */
interface AttributeWriter {
    fun text(name: String, value: String)
    fun long(name: String, value: Long)
}

class AttributeKey<T> private constructor(
    val name: String,
    val type: Type,
    private val emit: AttributeWriter.(T) -> Unit,
) : Attributes<T>() {
    enum class Type { String, Long }

    override val keys: List<AttributeKey<*>> = [this]
    override fun writeTo(writer: AttributeWriter, value: T) = writer.emit(value)

    companion object {
        fun string(name: String) = AttributeKey<String>(name, Type.String) { text(name, it) }
        fun long(name: String) = AttributeKey<Long>(name, Type.Long) { long(name, it) }
    }
}

/** Select the fields of A that can leave the application. No reflection or serialization. */
sealed class Attributes<A> {
    abstract val keys: List<AttributeKey<*>>
    abstract fun writeTo(writer: AttributeWriter, value: A)

    private class Group<A>(
        override val keys: List<AttributeKey<*>>,
        val emit: (AttributeWriter, A) -> Unit,
    ) : Attributes<A>() {
        override fun writeTo(writer: AttributeWriter, value: A) = emit(writer, value)
    }

    companion object {
        operator fun <A> invoke(vararg fields: Attributes<A>): Attributes<A> =
            Group(fields.flatMap { it.keys }) { writer, value ->
                for (field in fields) field.writeTo(writer, value)
            }
    }

    // Read a nested value once for the whole group.
    fun <B> from(read: (B) -> A): Attributes<B> =
        Group(keys) { writer, value -> writeTo(writer, read(value)) }

    fun optional(): Attributes<A?> =
        Group(keys) { writer, value -> if (value != null) writeTo(writer, value) }
}

// A causal reference can outlive the operation. It carries no span handle or coroutine.
interface SpanLink {
    object None : SpanLink
}

enum class SpanParent { Current, Root }

interface Tracer {
    suspend fun currentLink(): SpanLink

    suspend fun <I, O, R : O> trace(
        span: Span<I, O>,
        input: I,
        parent: SpanParent,
        links: List<SpanLink>,
        block: suspend () -> R,
    ): R

    object None : Tracer {
        override suspend fun currentLink() = SpanLink.None
        override suspend fun <I, O, R : O> trace(
            span: Span<I, O>,
            input: I,
            parent: SpanParent,
            links: List<SpanLink>,
            block: suspend () -> R,
        ): R = block()
    }
}

context(tracer: Tracer)
suspend fun currentSpanLink(): SpanLink = tracer.currentLink()

class Span<I, O> private constructor(
    val name: String,
    val input: Attributes<I>,
    val result: Attributes<O>,
) {
    companion object {
        operator fun invoke(name: String) = invoke(name, Attributes<Unit>())
        operator fun <I> invoke(name: String, input: Attributes<I>) = Span(name, input, Attributes<Any?>())
    }

    fun <A> recordResult(fields: Attributes<A>): Span<I, A> = Span(name, input, fields)

    context(tracer: Tracer)
    suspend operator fun <R : O> invoke(
        value: I,
        links: List<SpanLink> = [],
        parent: SpanParent = SpanParent.Current,
        block: suspend () -> R,
    ): R = tracer.trace(this, value, parent, links, block)
}

context(_: Tracer)
suspend operator fun <O, R : O> Span<Unit, O>.invoke(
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
