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
    fun duplicateKeys(): Set<String> = duplicates(keys)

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

internal fun duplicates(keys: List<AttributeKey<*>>): Set<String> = buildSet {
    val seen = mutableSetOf<String>()
    for (key in keys) if (!seen.add(key.name)) add(key.name)
}

// A causal reference can outlive the operation. It carries no span handle or coroutine.
interface SpanLink {
    object None : SpanLink
}

enum class SpanParent { Current, Root }

interface Tracer {
    suspend fun currentLink(): SpanLink

    suspend fun <I, E, O, R : O> trace(
        span: Span<I, O>,
        input: I,
        parent: SpanParent,
        links: List<SpanLink>,
        error: SpanError<E>,
        block: suspend ((E) -> Unit) -> R,
    ): R

    object None : Tracer {
        override suspend fun currentLink() = SpanLink.None
        override suspend fun <I, E, O, R : O> trace(
            span: Span<I, O>,
            input: I,
            parent: SpanParent,
            links: List<SpanLink>,
            error: SpanError<E>,
            block: suspend ((E) -> Unit) -> R,
        ): R = block {}
    }
}

context(tracer: Tracer)
suspend fun currentSpanLink(): SpanLink = tracer.currentLink()

class SpanError<E>(
    val attributes: Attributes<E> = Attributes(),
    val failureType: ((E) -> String?)? = null,
) {
    val keys = if (failureType == null) attributes.keys else attributes.keys + errorType

    companion object {
        val errorType = AttributeKey.string("error.type")
    }
}

private val noErrors = SpanError(Attributes<Nothing>())

class FallibleSpan<I, E, O>(val span: Span<I, O>, val error: SpanError<E>) {
    // Success and rejection are mutually exclusive.
    fun duplicateKeys(): Set<String> = span.duplicateKeys() + duplicates(span.attributes.keys + error.keys)
}

class Span<I, O>(
    val name: String,
    val attributes: Attributes<I>,
    val result: Attributes<O>,
) {
    companion object {
        operator fun invoke(name: String) = invoke(name, Attributes<Unit>())
        operator fun <I> invoke(name: String, attributes: Attributes<I>) = Span(name, attributes, Attributes<Any?>())
        operator fun <O> invoke(name: String, attributes: Attributes<Unit> = Attributes(), result: Attributes<O>) =
            Span<Unit, O>(name, attributes, result)

        operator fun <E> invoke(name: String, error: SpanError<E>) = FallibleSpan(Span(name), error)
        operator fun <I, E> invoke(name: String, attributes: Attributes<I>, error: SpanError<E>) =
            FallibleSpan(Span(name, attributes), error)
        operator fun <E, O> invoke(name: String, error: SpanError<E>, result: Attributes<O>) =
            FallibleSpan(Span(name, result = result), error)
        operator fun <I, E, O> invoke(name: String, attributes: Attributes<I>, error: SpanError<E>, result: Attributes<O>) =
            FallibleSpan(Span(name, attributes, result), error)
    }

    fun duplicateKeys(): Set<String> = duplicates(attributes.keys + result.keys)

    context(tracer: Tracer)
    suspend operator fun <R : O> invoke(
        value: I,
        links: List<SpanLink> = [],
        parent: SpanParent = SpanParent.Current,
        block: suspend () -> R,
    ): R = tracer.trace(this, value, parent, links, noErrors) { block() }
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
