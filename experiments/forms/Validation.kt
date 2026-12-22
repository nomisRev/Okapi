package http

/** The same declaration after adding one rule, so that .list(), .nullable() and .limit() stay available. */
interface Validatable<A, out Self> {
    fun validate(rule: Rule<A>): Self
}

sealed interface Constraint {
    data class Bounds(val min: Any?, val max: Any?) : Constraint
    data class Length(val min: Int, val max: Int?) : Constraint
    data class Pattern(val source: String) : Constraint
    data class Size(val min: Int, val max: Int?) : Constraint
    data class Custom(val reason: String) : Constraint
}

class Rule<A> internal constructor(
    val constraint: Constraint,
    private val reason: String,
    private val accepts: (A) -> Boolean,
) {
    internal fun check(value: A): A {
        if (!accepts(value)) throw Violation(reason)
        return value
    }
}

internal class Violation(val reason: String) : IllegalArgumentException(reason)

internal inline fun <A> checked(place: In, name: String, run: () -> A): A = try {
    run()
} catch (e: Violation) {
    throw Rejected(listOf(Problem(place, name, false, e.reason)))
}

fun <A, S> Validatable<A, S>.validate(reason: String, accepts: (A) -> Boolean): S =
    validate(Rule(Constraint.Custom(reason), reason, accepts))

private fun finite(value: Any?): Boolean = when (value) {
    is Double -> value.isFinite()
    is Float -> value.isFinite()
    else -> true
}

// Floating-point ranges include both signs of zero. Generic compareTo distinguishes them.
private fun <A : Comparable<A>> atMost(a: A, b: A): Boolean = when {
    a is Double && b is Double -> a.toDouble() <= b.toDouble()
    a is Float && b is Float -> a.toFloat() <= b.toFloat()
    else -> a <= b
}

private fun <A : Comparable<A>, S> Validatable<A, S>.bounds(min: A? = null, max: A? = null): S {
    require(finite(min) && finite(max)) { "Bounds must be finite" }
    require(min == null || max == null || atMost(min, max)) { "Empty range $min..$max" }
    val reason = when {
        min == null -> "expected at most $max"
        max == null -> "expected at least $min"
        else -> "expected $min through $max"
    }
    return validate(Rule(Constraint.Bounds(min, max), reason) {
        finite(it) && (min == null || atMost(min, it)) && (max == null || atMost(it, max))
    })
}

fun <A : Comparable<A>, S> Validatable<A, S>.range(values: ClosedRange<A>): S =
    bounds(values.start, values.endInclusive)

fun <A : Comparable<A>, S> Validatable<A, S>.min(value: A): S = bounds(min = value)
fun <A : Comparable<A>, S> Validatable<A, S>.max(value: A): S = bounds(max = value)

// JSON Schema Validation 2020-12, 6.3.1–6.3.2. Count Unicode code points.
private fun String.codePointsCount(): Int {
    var count = 0
    var i = 0
    while (i < length) {
        if (this[i++].isHighSurrogate() && i < length && this[i].isLowSurrogate()) i++
        count++
    }
    return count
}

fun <S> Validatable<String, S>.length(min: Int = 0, max: Int? = null): S {
    require(min >= 0 && (max == null || max >= min))
    return validate(Rule(Constraint.Length(min, max), "expected length $min..${max ?: "*"}") {
        val n = it.codePointsCount()
        n >= min && (max == null || n <= max)
    })
}

// JSON Schema Validation 2020-12, 6.3.3. Use explicit anchors for a whole-value match.
fun <S> Validatable<String, S>.pattern(source: String): S {
    val regex = Regex(source)
    return validate(Rule(Constraint.Pattern(source), "does not match $source", regex::containsMatchIn))
}

fun <A : Collection<*>, S> Validatable<A, S>.size(min: Int = 0, max: Int? = null): S {
    require(min >= 0 && (max == null || max >= min))
    return validate(Rule(Constraint.Size(min, max), "expected size $min..${max ?: "*"}") {
        it.size >= min && (max == null || it.size <= max)
    })
}

fun <A : Any, W : Place> Parameter<A, W>.nullable(): Part<A?, W> = optional()
fun <A : Any> Body<A>.nullable(): Part<A?, Anywhere> = optional()

internal fun Doc.withRule(rule: Rule<*>) = Doc(
    location, name, type, required, mediaTypes, limit, streamed, fields, field, constraints + rule.constraint,
)
