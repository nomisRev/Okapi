package observation

import kotlin.enums.enumEntries

/** Only a classifier supplies a finite set of metric labels. */
sealed interface ErrorFields<E> {
    val keys: List<AttributeKey<*>>
}

class Category<K> internal constructor(val kind: K, val label: String, val isFailure: Boolean)

/** K identifies a declared category. Only the precomputed labels can reach a metric. */
class ErrorClassifier<E, K : Any> private constructor(
    val dimension: AttributeKey<String>,
    private val categories: Map<K, Category<K>>,
    private val select: (E) -> K,
    val attributes: Attributes<E>,
) : ErrorFields<E> {
    override val keys = buildList {
        add(dimension)
        addAll(attributes.keys)
        if (categories.values.any { it.isFailure }) add(errorType)
    }

    operator fun invoke(error: E): Category<K> =
        categories[select(error)] ?: error("Undeclared error category")

    /** Add failures for this operation. The original classification stays reusable. */
    fun failWhen(predicate: (K) -> Boolean) = ErrorClassifier(
        dimension, categories.mapValues { Category(it.key, it.value.label, it.value.isFailure || predicate(it.key)) },
        select, attributes,
    )

    /** Only spans can see these extra fields. */
    fun withAttributes(fields: Attributes<E>) = ErrorClassifier(dimension, categories, select, fields)

    companion object {
        val errorType = AttributeKey.string("error.type")

        inline fun <E, reified K : Enum<K>> from(
            dimension: String,
            noinline label: (K) -> String = { it.name },
            noinline select: (E) -> K,
        ) = from(dimension, enumEntries<K>(), label, select)

        fun <E, K : Any> from(
            dimension: String,
            values: List<K>,
            label: (K) -> String,
            select: (E) -> K,
        ): ErrorClassifier<E, K> {
            val categories = values.associateWith { Category(it, label(it), false) }
            return ErrorClassifier(AttributeKey.string(dimension), categories, select, Attributes())
        }
    }
}
