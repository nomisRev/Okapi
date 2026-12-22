package http

/** Counts apply to occurrences of a wire name, including empty values. */
class Occurrences private constructor(val min: Int, val max: Int?, val repeated: Boolean) {
    init {
        require(min >= 0 && (max == null || max >= 1 && max >= min)) { "Invalid field occurrence bounds" }
    }

    companion object {
        val One = Occurrences(1, 1, false)
        val Optional = Occurrences(0, 1, false)
        fun repeated(min: Int = 0, max: Int? = null) = Occurrences(min, max, true)
    }

    internal fun problem(name: String, size: Long, location: In = In.Field): Problem? = when {
        size < min -> Problem(location, name, size == 0L, "expected at least $min, received $size")
        max != null && size > max -> Problem(location, name, false, "expected at most $max, received $size")
        else -> null
    }

    internal fun checkSize(doc: Doc, size: Int) {
        problem(doc.name, size.toLong(), doc.location)?.let { throw Rejected(listOf(it)) }
    }
}

enum class FieldKind { Text, Integer, Number, Boolean, File }

data class FieldShape(val kind: FieldKind, val occurrences: Occurrences)

internal fun Scalar<*>.kind() = when (original ?: this) {
    Scalar.boolean -> FieldKind.Boolean
    Scalar.float, Scalar.double -> FieldKind.Number
    Scalar.byte, Scalar.short, Scalar.int, Scalar.long,
    Scalar.ubyte, Scalar.ushort, Scalar.uint, Scalar.ulong -> FieldKind.Integer
    else -> FieldKind.Text
}

internal fun Doc.withCount(count: Occurrences) = Doc(
    location, name, type, count.min > 0, mediaTypes, limit, streamed,
    field = requireNotNull(field).copy(occurrences = count), constraints = constraints,
)

// The wrapper checks the same bounds on both sides. A List<T> alone cannot guarantee a minimum.
internal fun <C : Collection<*>, W : Place> Part<C, W>.bounded(count: Occurrences): Part<C, W> {
    val doc = docs.single().withCount(count)
    return PartOf(
        listOf(doc),
        { input -> read(input).also { count.checkSize(doc, it.size) } },
        { values, out ->
            count.checkSize(doc, values.size)
            write(values, out)
        },
    )
}

fun <A, W : Place> Parameter<A, W>.list(min: Int = 0, max: Int? = null): Part<List<A>, W> =
    list().bounded(Occurrences.repeated(min, max))

fun <A, W : Place> Parameter<A, W>.set(min: Int = 0, max: Int? = null): Part<Set<A>, W> =
    set().bounded(Occurrences.repeated(min, max))

/** One instance per read or write. Unknown names have no entry and consume no counter. */
internal class Counts(fields: List<Doc>) {
    private val bounds = fields.associate { it.name to requireNotNull(it.field).occurrences }
    private val seen = mutableMapOf<String, Long>()

    fun accept(name: String) {
        val count = bounds[name] ?: return
        val n = (seen[name] ?: 0L) + 1
        if (count.max != null && n > count.max) throw Rejected(listOf(count.problem(name, n)!!))
        seen[name] = n
    }

    fun finish() {
        val errors = bounds.mapNotNull { (name, count) -> count.problem(name, seen[name] ?: 0L) }
        if (errors.isNotEmpty()) throw Rejected(errors)
    }
}
