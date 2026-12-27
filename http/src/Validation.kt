package http

import kotlinx.io.bytestring.ByteString

/** The same declaration after adding one rule, so that .list(), .nullable() and .limit() stay available. */
interface Validatable<A, out Self> {
    fun validate(rule: Rule<A>): Self
}

sealed interface Constraint {
    data class Bounds<A : Comparable<A>>(val min: A?, val max: A?) : Constraint {
        init {
            require(finite(min) && finite(max)) { "Bounds must be finite" }
            require(min == null || max == null || atMost(min, max)) { "Empty range $min..$max" }
        }

        // A chain of rules has one value type. A transform starts a new chain.
        @Suppress("UNCHECKED_CAST")
        internal fun intersect(next: Bounds<*>): Bounds<A> {
            next as Bounds<A>
            return Bounds(
                if (min == null || next.min != null && atMost(min, next.min)) next.min else min,
                if (max == null || next.max != null && atMost(next.max, max)) next.max else max,
            )
        }
    }
    data class Length(val min: Int, val max: Int?) : Constraint { init { validCount(min, max) } }
    data class Pattern(val source: String) : Constraint
    data class Size(val min: Int, val max: Int?) : Constraint { init { validCount(min, max) } }
    data class Custom(val reason: String) : Constraint
}

/** A list or set of occurrences of one name. Bounds count decoded members, after deduplication for sets. */
data class Repetition(val min: Int, val max: Int?, val distinct: Boolean) {
    init { validCount(min, max) }

    internal fun check(location: In, name: String, size: Int) {
        problem(location, name, size)?.let { throw Rejected([it]) }
    }

    internal fun problem(location: In, name: String, size: Int): Problem? {
        val reason = when {
            size < min -> "expected at least $min, received $size"
            max != null && size > max -> "expected at most $max, received $size"
            else -> return null
        }
        return Problem(location, name, size == 0, reason)
    }
}

private fun validCount(min: Int, max: Int?) {
    require(min >= 0 && (max == null || max >= min)) { "Invalid count $min..${max ?: "*"}" }
}

internal fun <A : Comparable<A>> least(a: A?, b: A?): A? = when {
    a == null -> b
    b == null -> a
    else -> minOf(a, b)
}

/** The documentation keeps the tightest bounds. The checks still run in declaration order. */
internal fun List<Rule<*>>.constraints(prior: List<Constraint> = []): List<Constraint> = buildList {
    addAll(prior)
    for (rule in this@constraints) {
        val next = rule.constraint
        val index = indexOfFirst { it::class == next::class }
        if (index < 0 || next is Constraint.Custom || next is Constraint.Pattern) {
            add(next)
            continue
        }
        val prev = this[index]
        this[index] = when {
            prev is Constraint.Bounds<*> && next is Constraint.Bounds<*> -> prev.intersect(next)
            prev is Constraint.Length && next is Constraint.Length -> Constraint.Length(maxOf(prev.min, next.min), least(prev.max, next.max))
            prev is Constraint.Size && next is Constraint.Size -> Constraint.Size(maxOf(prev.min, next.min), least(prev.max, next.max))
            else -> error("Unknown constraint $next")
        }
    }
}

class Rule<A> internal constructor(
    val constraint: Constraint,
    private val reason: String,
    private val accepts: (A) -> Boolean,
) {
    internal fun check(value: A) {
        if (!accepts(value)) throw Violation(reason)
    }
}

internal fun <A> List<Rule<A>>.check(value: A): A {
    for (index in indices) this[index].check(value)
    return value
}

internal class Violation(val reason: String) : IllegalArgumentException(reason)

internal inline fun <A> checked(place: In, name: String, run: () -> A): A = try {
    run()
} catch (e: Violation) {
    throw Rejected([Problem(place, name, false, e.reason)])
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
    return validate(Rule(Constraint.Length(min, max), "expected length $min..${max ?: "*"}") {
        val n = it.codePointsCount()
        n >= min && (max == null || n <= max)
    })
}

// JSON Schema Validation 2020-12, 6.3.3. Use explicit anchors for a whole-value match.
fun <S> Validatable<String, S>.pattern(source: String): S {
    // Kotlin/JS lets the host's SyntaxError escape the Regex constructor.
    val regex = try {
        Regex(source)
    } catch (cause: Throwable) {
        if (cause is IllegalArgumentException || cause is Error) throw cause
        throw IllegalArgumentException("Invalid pattern $source", cause)
    }
    return validate(Rule(Constraint.Pattern(source), "does not match $source", regex::containsMatchIn))
}

fun <A : Collection<*>, S> Validatable<A, S>.size(min: Int = 0, max: Int? = null): S {
    return validate(Rule(Constraint.Size(min, max), "expected size $min..${max ?: "*"}") {
        it.size >= min && (max == null || it.size <= max)
    })
}

/** Counts payload bytes. Unlike [Body.limit], this applies to writes as well. */
data class ByteSize(val min: Long, val max: Long?) : Constraint {
    init { require(min >= 0 && (max == null || max >= min)) { "Invalid byte count $min..${max ?: "*"}" } }

    internal fun intersect(next: ByteSize): ByteSize = ByteSize(maxOf(min, next.min), least(max, next.max))

    internal fun check(n: Long, end: Boolean, refused: (List<Problem>) -> Exception, location: In = In.Body, name: String = "body") {
        // RFC 9110, 15.5.14: content larger than the server is willing to process.
        if (max != null && n > max) throw refused([Problem(location, name, false, "more than $max bytes", Status.ContentTooLarge)])
        if (end && n < min) throw refused([Problem(location, name, false, "fewer than $min bytes")])
    }
}

/** Check the payload before decoding it and after encoding it, even for a custom binary codec. */
fun Body<ByteString>.byteSize(min: Long = 0, max: Long? = null): Body<ByteString> =
    withByteSize(ByteSize(min, max))
