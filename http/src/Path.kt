package http

import arrow.core.Tuple4
import arrow.core.Tuple5
import arrow.core.Tuple6
import arrow.core.Tuple7
import arrow.core.Tuple8
import arrow.core.Tuple9
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.uuid.Uuid

// A path is a value: `"users" / Path.int("id")`. Its captures are declared in it, once.
// They reach the input one way only, through the block of the endpoint: `{ id -> Parts.SaveUser(id = id, …) }`.

/**
 * A segment of a path that is a value: `Path.int("id")`. With a scalar of your own it is `Capture("id", scalar)`.
 * It is not a part: the endpoint turns it into one for the block that builds the input.
 */
class Capture<A>(val name: String, internal val scalar: Scalar<A>, private val description: String? = null) : Validatable<A, Capture<A>> {
    init {
        // OpenAPI 3.2, 4.8.2: `template-expression-param-name = 1*( %x00-7A / %x7C / %x7E-10FFFF )`, so that `template` is one.
        require(name.isNotEmpty() && '{' !in name && '}' !in name) { "A capture name is not empty and holds neither `{` nor `}` (OpenAPI 3.2, 4.8.2): `$name`." }
    }

    override fun validate(rule: Rule<A>): Capture<A> = Capture(name, scalar.validate(rule), description)

    fun description(text: String): Capture<A> = Capture(name, scalar, text)

    operator fun div(next: String): Path1<A> = Path1([this] + words(next), this)

    operator fun <B> div(next: Capture<B>): Path2<A, B> = Path2([this, next], this, next)

    /**
     * The same segment, seen as another type: `Path.string("owner").transform(::Owner, Owner::value)`.
     * Two captures of two types cannot be taken for each other. A segment that [to] refuses is another path.
     */
    fun <B> transform(to: (A) -> B, from: (B) -> A): Capture<B> = Capture(name, scalar.transform(to, from), description)

    @Deprecated("A capture is read and written, so $BOTH_DIRECTIONS", level = DeprecationLevel.ERROR)
    fun <B> map(to: (A) -> B): Capture<B> = throw UnsupportedOperationException()

    internal fun part(): Part<A, InRequest> = PartOf(
        [scalar.doc(In.Path, name, description)],
        { message ->
            // A capture that a router matched was parsed then: its value is kept, and not parsed again.
            val captures = message.captures
            val parsed = if (captures is Captured) captures.parsed(name) else Refused
            @Suppress("UNCHECKED_CAST")
            if (parsed !== Refused) parsed as A else scalar.parse(In.Path, name, captures[name])
        },
        { value, message ->
            val segment = checked(In.Path, name) { scalar.render(value) }
            // A server reads an empty segment as no capture: `/users/` is another path than the user "".
            require(segment.isNotEmpty()) { "The capture {$name} is written as an empty segment, which is no capture." }
            message.captures[name] = segment
        },
    )
}

/** The receiver of a path declaration such as `Path { "users" / int("id") }`. */
typealias PathDSL = Path.Companion

/**
 * Fixed words and captures. [F] is the block that takes the captures, in the order of the path, and gives the input:
 * one function type stands for every number of captures, so an endpoint is one function and not one for each number.
 * [Path1] to [Path9] say how many captures there are, and of which types.
 */
sealed class Path<in F>(internal val segments: List<Any>) { // String | Capture<*>
    internal val captures: List<Capture<*>> get() = segments.filterIsInstance<Capture<*>>()

    init {
        // A capture is found by its name.
        val twice = captures.groupBy { it.name }.filterValues { it.size > 1 }.keys
        check(twice.isEmpty()) { "The path ${show()} has the captures $twice more than once." }
    }

    /** The input that [block] builds from the captures of this path. */
    internal abstract fun input(block: F): Part<*, InRequest>

    // For [match], once per path: the word at each segment (`null` at a capture), and the segment, name and scalar of each capture.
    private val words: Array<String?> = Array(segments.size) { segments[it] as? String }
    private val positions: IntArray = segments.indices.filter { segments[it] is Capture<*> }.toIntArray()
    private val names: Array<String> = Array(positions.size) { (segments[positions[it]] as Capture<*>).name }
    private val scalars: Array<Scalar<*>> = Array(positions.size) { (segments[positions[it]] as Capture<*>).scalar }
    // A plain string is its segment: a path of those alone keeps no values, and its captures are read from the segments.
    private val keeps: Boolean = scalars.any { it !== Scalar.string }

    /** The captured segments by name, or `null` when the path is another one. A capture that does not parse is another path. */
    internal fun match(path: List<String>): Map<String, String>? {
        if (path.size != words.size) return null
        for (index in words.indices) {
            val word = words[index] ?: continue
            if (word != path[index]) return null
        }
        if (names.isEmpty()) return emptyMap()
        val values = arrayOfNulls<String>(names.size)
        val parsed = if (keeps) arrayOfNulls<Any?>(names.size) else null
        for (capture in names.indices) {
            val segment = path[positions[capture]]
            // `/users/` is not the user "": an empty segment is no capture, whatever its scalar takes.
            if (segment.isEmpty()) return null
            val scalar = scalars[capture]
            val tryParse = scalar.tryParse
            if (tryParse == null) {
                // A scalar of your own parses with an exception: it is parsed again when it is read.
                if (!scalar.accepts(segment)) return null
                parsed?.set(capture, Refused)
            } else {
                val value = tryParse(segment)
                if (value === Refused) return null
                parsed?.set(capture, value)
            }
            values[capture] = segment
        }
        return Captured(names, values, parsed)
    }

    /** Whether [match] finds this path, without keeping the captures: for a check that does not read them. */
    internal fun matches(path: List<String>): Boolean {
        if (path.size != words.size) return false
        for (index in words.indices) {
            val word = words[index] ?: continue
            if (word != path[index]) return false
        }
        for (capture in positions.indices) {
            val segment = path[positions[capture]]
            if (segment.isEmpty()) return false
            val scalar = scalars[capture]
            val tryParse = scalar.tryParse
            if (if (tryParse == null) !scalar.accepts(segment) else tryParse(segment) === Refused) return false
        }
        return true
    }

    internal fun render(captured: Map<String, String>): List<String> =
        segments.map { if (it is Capture<*>) captured.getValue(it.name) else it as String }

    /** Two paths of one shape answer the same requests. */
    internal fun shape(): List<String> = segments.map { if (it is Capture<*>) "{${it.scalar.type}}" else it as String }

    /** The path with its literal segments escaped as in [Request.target] and its captures in braces, e.g. `/users/{id}`. */
    val template: String
        get() = buildString {
            // OpenAPI 3.2, 4.8.2. A literal "{id}" on the wire is "%7Bid%7D".
            if (segments.isEmpty()) append('/')
            for (segment in segments) {
                append('/')
                if (segment is Capture<*>) append('{').append(segment.name).append('}')
                else escaped(segment as String)
            }
        }

    private fun show(): String = segments.joinToString("/", prefix = "/") { if (it is Capture<*>) "{${it.name}}" else it as String }

    override fun toString(): String = show()

    /** The same path after [words]. */
    internal abstract fun prefixed(words: List<String>): Path<F>

    /** The captures: `Path.int("id")`. It has a function for each scalar of the standard library. */
    companion object {
        /** Build the path once and retain its concrete type when reusing it. */
        inline operator fun <P : Path<*>> invoke(build: PathDSL.() -> P): P = build()

        /** A reusable path with no captures. */
        operator fun invoke(text: String): Path0 = Path0(words(text))

        /** With a scalar of your own: `Path("day", myDate)`. */
        operator fun <A> invoke(name: String, scalar: Scalar<A>): Capture<A> = Capture(name, scalar)

        fun string(name: String): Capture<String> = Capture(name, Scalar.string)
        fun boolean(name: String): Capture<Boolean> = Capture(name, Scalar.boolean)
        fun char(name: String): Capture<Char> = Capture(name, Scalar.char)
        fun byte(name: String): Capture<Byte> = Capture(name, Scalar.byte)
        fun short(name: String): Capture<Short> = Capture(name, Scalar.short)
        fun int(name: String): Capture<Int> = Capture(name, Scalar.int)
        fun long(name: String): Capture<Long> = Capture(name, Scalar.long)
        fun ubyte(name: String): Capture<UByte> = Capture(name, Scalar.ubyte)
        fun ushort(name: String): Capture<UShort> = Capture(name, Scalar.ushort)
        fun uint(name: String): Capture<UInt> = Capture(name, Scalar.uint)
        fun ulong(name: String): Capture<ULong> = Capture(name, Scalar.ulong)
        fun float(name: String): Capture<Float> = Capture(name, Scalar.float)
        fun double(name: String): Capture<Double> = Capture(name, Scalar.double)
        fun uuid(name: String): Capture<Uuid> = Capture(name, Scalar.uuid)
        fun instant(name: String): Capture<Instant> = Capture(name, Scalar.instant)
        fun duration(name: String): Capture<Duration> = Capture(name, Scalar.duration)

        /** An enum, by the name of its entry: `Path.enum<Kind>("kind")`. */
        inline fun <reified E : Enum<E>> enum(name: String): Capture<E> = Capture(name, Scalar.enum<E>())
    }
}

/**
 * A path whose captures can be the input as they are, with no block: one capture is its value,
 * two are a pair, three are a triple and four through nine are Arrow tuples in path order.
 */
sealed class Captures<in F, T>(segments: List<Any>) : Path<F>(segments) {
    internal abstract fun whole(): Part<T, InRequest>
}

/**
 * The captures of a request, by name: the names are the path's, and only the values are made for a request.
 * A `LinkedHashMap` made for every request cost 56 bytes with no capture, and about 216 with two.
 */
internal class Captured(
    private val names: Array<String>,
    private val segments: Array<String?>,
    // The value of each segment, or [Refused] for one that its scalar can only parse with an exception.
    // `null` when every capture is a plain string, which is its segment.
    private val parsed: Array<Any?>?,
) : AbstractMap<String, String>() {
    /** The value of the capture [name], parsed when it was matched, or [Refused] when it was not. */
    fun parsed(name: String): Any? {
        val parsed = parsed ?: return Refused
        for (index in names.indices) if (names[index] == name) return parsed[index]
        return Refused
    }

    override val size: Int get() = names.size

    override fun get(key: String): String? {
        for (index in names.indices) if (names[index] == key) return segments[index]
        return null
    }

    override fun containsKey(key: String): Boolean = names.contains(key)

    override val entries: Set<Map.Entry<String, String>>
        get() = names.indices.associateTo(LinkedHashMap()) { names[it] to segments[it]!! }.entries
}

internal fun words(text: String): List<String> = text.split('/').filter { it.isNotEmpty() }

/** A path without a capture is written as a string: `"users"`, `"users/active"`. */
class Path0 internal constructor(segments: List<Any>) : Captures<() -> Part<*, InRequest>, Unit>(segments) {
    override fun whole(): Part<Unit, InRequest> = constant(Unit)

    override fun input(block: () -> Part<*, InRequest>): Part<*, InRequest> = block()

    override fun prefixed(words: List<String>): Path0 = Path0(words + segments)
}

internal fun literal(text: String): Path0 = Path(text)

operator fun <A> String.div(next: Capture<A>): Path1<A> = Path1(words(this) + next, next)

/** A path under a prefix: `"api/v1" / UserApi.user`. It keeps its captures, and so its type. */
@Suppress("UNCHECKED_CAST")
operator fun <P : Path<*>> String.div(next: P): P = next.prefixed(words(this)) as P

// Nine is the most path parameters that one operation has in the API Guru corpus of OpenAPI documents
// (2,528 documents, 100,978 operations, counted on the snapshot of 2026-12-03). Four would leave out 2.2% of them.
// The classes below are one class written nine times.

private const val TOO_MANY_CAPTURES = "A path has at most nine captures. Open an issue if you need more path parameters."

class Path1<A> internal constructor(
    segments: List<Any>,
    internal val a: Capture<A>,
) : Captures<(Part<A, InRequest>) -> Part<*, InRequest>, A>(segments) {
    override fun whole(): Part<A, InRequest> = a.part()

    override fun input(block: (Part<A, InRequest>) -> Part<*, InRequest>): Part<*, InRequest> =
        block(a.part())

    operator fun div(next: String): Path1<A> = Path1(segments + words(next), a)

    override fun prefixed(words: List<String>): Path1<A> = Path1(words + segments, a)

    operator fun <B> div(next: Capture<B>): Path2<A, B> = Path2(segments + next, a, next)
}

class Path2<A, B> internal constructor(
    segments: List<Any>,
    internal val a: Capture<A>,
    internal val b: Capture<B>,
) : Captures<(Part<A, InRequest>, Part<B, InRequest>) -> Part<*, InRequest>, Pair<A, B>>(segments) {
    override fun whole(): Part<Pair<A, B>, InRequest> = Parts.Pair(a.part(), b.part())

    override fun input(block: (Part<A, InRequest>, Part<B, InRequest>) -> Part<*, InRequest>): Part<*, InRequest> =
        block(a.part(), b.part())

    operator fun div(next: String): Path2<A, B> = Path2(segments + words(next), a, b)

    override fun prefixed(words: List<String>): Path2<A, B> = Path2(words + segments, a, b)

    operator fun <C> div(next: Capture<C>): Path3<A, B, C> = Path3(segments + next, a, b, next)
}

class Path3<A, B, C> internal constructor(
    segments: List<Any>,
    internal val a: Capture<A>,
    internal val b: Capture<B>,
    internal val c: Capture<C>,
) : Captures<(Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>) -> Part<*, InRequest>, Triple<A, B, C>>(segments) {
    override fun whole(): Part<Triple<A, B, C>, InRequest> = Parts.Triple(a.part(), b.part(), c.part())

    override fun input(block: (Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>) -> Part<*, InRequest>): Part<*, InRequest> =
        block(a.part(), b.part(), c.part())

    operator fun div(next: String): Path3<A, B, C> = Path3(segments + words(next), a, b, c)

    override fun prefixed(words: List<String>): Path3<A, B, C> = Path3(words + segments, a, b, c)

    operator fun <D> div(next: Capture<D>): Path4<A, B, C, D> = Path4(segments + next, a, b, c, next)
}

class Path4<A, B, C, D> internal constructor(
    segments: List<Any>,
    internal val a: Capture<A>,
    internal val b: Capture<B>,
    internal val c: Capture<C>,
    internal val d: Capture<D>,
) : Captures<(Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>) -> Part<*, InRequest>, Tuple4<A, B, C, D>>(segments) {
    override fun whole(): Part<Tuple4<A, B, C, D>, InRequest> = Parts.Tuple4(a.part(), b.part(), c.part(), d.part())

    override fun input(block: (Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>) -> Part<*, InRequest>): Part<*, InRequest> =
        block(a.part(), b.part(), c.part(), d.part())

    operator fun div(next: String): Path4<A, B, C, D> = Path4(segments + words(next), a, b, c, d)

    override fun prefixed(words: List<String>): Path4<A, B, C, D> = Path4(words + segments, a, b, c, d)

    operator fun <E> div(next: Capture<E>): Path5<A, B, C, D, E> = Path5(segments + next, a, b, c, d, next)
}

class Path5<A, B, C, D, E> internal constructor(
    segments: List<Any>,
    internal val a: Capture<A>,
    internal val b: Capture<B>,
    internal val c: Capture<C>,
    internal val d: Capture<D>,
    internal val e: Capture<E>,
) : Captures<(Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>, Part<E, InRequest>) -> Part<*, InRequest>, Tuple5<A, B, C, D, E>>(segments) {
    override fun whole(): Part<Tuple5<A, B, C, D, E>, InRequest> = Parts.Tuple5(a.part(), b.part(), c.part(), d.part(), e.part())

    override fun input(block: (Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>, Part<E, InRequest>) -> Part<*, InRequest>): Part<*, InRequest> =
        block(a.part(), b.part(), c.part(), d.part(), e.part())

    operator fun div(next: String): Path5<A, B, C, D, E> = Path5(segments + words(next), a, b, c, d, e)

    override fun prefixed(words: List<String>): Path5<A, B, C, D, E> = Path5(words + segments, a, b, c, d, e)

    operator fun <F> div(next: Capture<F>): Path6<A, B, C, D, E, F> = Path6(segments + next, a, b, c, d, e, next)
}

class Path6<A, B, C, D, E, F> internal constructor(
    segments: List<Any>,
    internal val a: Capture<A>,
    internal val b: Capture<B>,
    internal val c: Capture<C>,
    internal val d: Capture<D>,
    internal val e: Capture<E>,
    internal val f: Capture<F>,
) : Captures<(Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>, Part<E, InRequest>, Part<F, InRequest>) -> Part<*, InRequest>, Tuple6<A, B, C, D, E, F>>(segments) {
    override fun whole(): Part<Tuple6<A, B, C, D, E, F>, InRequest> = Parts.Tuple6(a.part(), b.part(), c.part(), d.part(), e.part(), f.part())

    override fun input(block: (Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>, Part<E, InRequest>, Part<F, InRequest>) -> Part<*, InRequest>): Part<*, InRequest> =
        block(a.part(), b.part(), c.part(), d.part(), e.part(), f.part())

    operator fun div(next: String): Path6<A, B, C, D, E, F> = Path6(segments + words(next), a, b, c, d, e, f)

    override fun prefixed(words: List<String>): Path6<A, B, C, D, E, F> = Path6(words + segments, a, b, c, d, e, f)

    operator fun <G> div(next: Capture<G>): Path7<A, B, C, D, E, F, G> = Path7(segments + next, a, b, c, d, e, f, next)
}

class Path7<A, B, C, D, E, F, G> internal constructor(
    segments: List<Any>,
    internal val a: Capture<A>,
    internal val b: Capture<B>,
    internal val c: Capture<C>,
    internal val d: Capture<D>,
    internal val e: Capture<E>,
    internal val f: Capture<F>,
    internal val g: Capture<G>,
) : Captures<(Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>, Part<E, InRequest>, Part<F, InRequest>, Part<G, InRequest>) -> Part<*, InRequest>, Tuple7<A, B, C, D, E, F, G>>(segments) {
    override fun whole(): Part<Tuple7<A, B, C, D, E, F, G>, InRequest> = Parts.Tuple7(a.part(), b.part(), c.part(), d.part(), e.part(), f.part(), g.part())

    override fun input(block: (Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>, Part<E, InRequest>, Part<F, InRequest>, Part<G, InRequest>) -> Part<*, InRequest>): Part<*, InRequest> =
        block(a.part(), b.part(), c.part(), d.part(), e.part(), f.part(), g.part())

    operator fun div(next: String): Path7<A, B, C, D, E, F, G> = Path7(segments + words(next), a, b, c, d, e, f, g)

    override fun prefixed(words: List<String>): Path7<A, B, C, D, E, F, G> = Path7(words + segments, a, b, c, d, e, f, g)

    operator fun <H> div(next: Capture<H>): Path8<A, B, C, D, E, F, G, H> = Path8(segments + next, a, b, c, d, e, f, g, next)
}

class Path8<A, B, C, D, E, F, G, H> internal constructor(
    segments: List<Any>,
    internal val a: Capture<A>,
    internal val b: Capture<B>,
    internal val c: Capture<C>,
    internal val d: Capture<D>,
    internal val e: Capture<E>,
    internal val f: Capture<F>,
    internal val g: Capture<G>,
    internal val h: Capture<H>,
) : Captures<(Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>, Part<E, InRequest>, Part<F, InRequest>, Part<G, InRequest>, Part<H, InRequest>) -> Part<*, InRequest>, Tuple8<A, B, C, D, E, F, G, H>>(segments) {
    override fun whole(): Part<Tuple8<A, B, C, D, E, F, G, H>, InRequest> = Parts.Tuple8(a.part(), b.part(), c.part(), d.part(), e.part(), f.part(), g.part(), h.part())

    override fun input(block: (Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>, Part<E, InRequest>, Part<F, InRequest>, Part<G, InRequest>, Part<H, InRequest>) -> Part<*, InRequest>): Part<*, InRequest> =
        block(a.part(), b.part(), c.part(), d.part(), e.part(), f.part(), g.part(), h.part())

    operator fun div(next: String): Path8<A, B, C, D, E, F, G, H> = Path8(segments + words(next), a, b, c, d, e, f, g, h)

    override fun prefixed(words: List<String>): Path8<A, B, C, D, E, F, G, H> = Path8(words + segments, a, b, c, d, e, f, g, h)

    operator fun <I> div(next: Capture<I>): Path9<A, B, C, D, E, F, G, H, I> = Path9(segments + next, a, b, c, d, e, f, g, h, next)
}

class Path9<A, B, C, D, E, F, G, H, I> internal constructor(
    segments: List<Any>,
    internal val a: Capture<A>,
    internal val b: Capture<B>,
    internal val c: Capture<C>,
    internal val d: Capture<D>,
    internal val e: Capture<E>,
    internal val f: Capture<F>,
    internal val g: Capture<G>,
    internal val h: Capture<H>,
    internal val i: Capture<I>,
) : Captures<(Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>, Part<E, InRequest>, Part<F, InRequest>, Part<G, InRequest>, Part<H, InRequest>, Part<I, InRequest>) -> Part<*, InRequest>, Tuple9<A, B, C, D, E, F, G, H, I>>(segments) {
    override fun whole(): Part<Tuple9<A, B, C, D, E, F, G, H, I>, InRequest> = Parts.Tuple9(a.part(), b.part(), c.part(), d.part(), e.part(), f.part(), g.part(), h.part(), i.part())

    override fun input(block: (Part<A, InRequest>, Part<B, InRequest>, Part<C, InRequest>, Part<D, InRequest>, Part<E, InRequest>, Part<F, InRequest>, Part<G, InRequest>, Part<H, InRequest>, Part<I, InRequest>) -> Part<*, InRequest>): Part<*, InRequest> =
        block(a.part(), b.part(), c.part(), d.part(), e.part(), f.part(), g.part(), h.part(), i.part())

    operator fun div(next: String): Path9<A, B, C, D, E, F, G, H, I> = Path9(segments + words(next), a, b, c, d, e, f, g, h, i)

    override fun prefixed(words: List<String>): Path9<A, B, C, D, E, F, G, H, I> = Path9(words + segments, a, b, c, d, e, f, g, h, i)

    @Deprecated(TOO_MANY_CAPTURES, level = DeprecationLevel.ERROR)
    operator fun div(next: Capture<*>): Path9<A, B, C, D, E, F, G, H, I> = throw UnsupportedOperationException()
}
