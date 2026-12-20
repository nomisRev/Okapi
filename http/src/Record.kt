package http

import arrow.core.Tuple4
import arrow.core.Tuple5
import arrow.core.Tuple6
import arrow.core.Tuple7
import arrow.core.Tuple8
import arrow.core.Tuple9

// Records and sums. You declare the class, the generator writes its constructor over parts.

/**
 * On a class, it asks for `Parts.TheClass(…)`: the constructor of the class, taking a part where the class takes a value.
 * It says nothing about where a property goes on the wire. That is said in the call, once, by name.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class Parts {
    /** The generated constructors hang off this object: `Parts.SaveUser(id = …)`. */
    companion object
}

/**
 * On a sealed type, it asks for `Cases.TheType(…)`: one named case for each subclass.
 * Each subclass also gets its `Parts.TheType.TheSubclass(…)`.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class Cases {
    /** The generated functions hang off this object: `Cases.ApiError(notFound = …)`. */
    companion object
}

/** Marks what generated code calls. By hand, call the generated function. */
@RequiresOptIn("This is called by generated code. Annotate the class with @Parts or @Cases and call the generated function.")
@Retention(AnnotationRetention.BINARY)
annotation class GeneratedApi

/**
 * On a generated `Parts.TheClass(…)`: each parameter is the property of that name.
 * The checker of the compiler plugin reads it, to tell that a capture fills the property of another name.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
annotation class PartsConstructor

internal fun List<Doc>.requireDistinct(what: String) {
    // The name of a header is the same name in any case.
    val twice = groupBy { it.location to if (it.location == In.Header) it.name.lowercase() else it.name }.filterValues { it.size > 1 }
        .values.map { it.first().location to it.first().name }
    check(twice.isEmpty()) {
        twice.joinToString("; ", postfix = ".") { [location, name] ->
            if (location == In.Body) "$what reads the body twice" else "$what reads the ${location.name.lowercase()} '$name' twice"
        }
    }
    // A body says its media type itself.
    check(none { it.location == In.Body } || none { it.location == In.Header && it.name.equals(CONTENT_TYPE, ignoreCase = true) }) {
        "$what reads the header '$CONTENT_TYPE', and that is the media type of its body: the body reads and writes it."
    }
}

private class Record<T, W : InRequest>(val parts: List<Part<*, W>>, val take: (T) -> Array<Any?>, val build: (Array<Any?>) -> T) :
    Part<T, W> {
    override val docs: List<Doc> = parts.flatMap { it.docs }

    init {
        docs.requireDistinct("A record")
    }

    /** The parts do not depend on each other, so all of them are read and all the problems are reported. */
    override fun read(message: Incoming): T {
        val values = arrayOfNulls<Any?>(parts.size)
        val problems = ArrayList<Problem>()
        for ([index, part] in parts.withIndex()) {
            try {
                values[index] = part.read(message)
            } catch (e: Rejected) {
                problems += e.problems
            }
        }
        if (problems.isNotEmpty()) throw Rejected(problems)
        return build(values)
    }

    @Suppress("UNCHECKED_CAST")
    override fun write(value: T, message: Outgoing) {
        val values = take(value)
        for ([index, part] in parts.withIndex()) (part as Part<Any?, W>).write(values[index], message)
    }
}

/**
 * A record: its parts in the order of the constructor, the values of a [T] in that order, and a [T] from values.
 * It can travel where all of its parts can.
 */
@GeneratedApi
fun <T, W : InRequest> record(
    type: String,
    names: List<String>,
    parts: List<Part<*, W>>,
    take: (T) -> Array<Any?>,
    build: (Array<Any?>) -> T,
): Part<T, W> {
    // Captures come to the block by position, so the name is what tells two of them apart.
    for ([index, part] in parts.withIndex()) {
        val capture = part.docs.singleOrNull()?.takeIf { it.location == In.Path } ?: continue
        check(capture.name == names[index]) {
            "$type.${names[index]} is filled from the capture '${capture.name}'. In a record, a capture has the name of its property."
        }
    }
    return Record(parts, take, build)
}

// Tuples are classes too. Their constructors over parts come with the library.

@Suppress("UNCHECKED_CAST", "FunctionName", "UnusedReceiverParameter")
fun <A, B, W : InRequest> Parts.Companion.Pair(first: Part<A, W>, second: Part<B, W>): Part<Pair<A, B>, W> =
    Record(listOf(first, second), { arrayOf(it.first, it.second) }) { kotlin.Pair(it[0] as A, it[1] as B) }

@Suppress("UNCHECKED_CAST", "FunctionName", "UnusedReceiverParameter")
fun <A, B, C, W : InRequest> Parts.Companion.Triple(first: Part<A, W>, second: Part<B, W>, third: Part<C, W>): Part<Triple<A, B, C>, W> =
    Record(listOf(first, second, third), { arrayOf(it.first, it.second, it.third) }) {
        kotlin.Triple(it[0] as A, it[1] as B, it[2] as C)
    }

// Past three it is a tuple of Arrow, up to nine. A class with names reads better: `@Parts` on it gives `Parts.TheClass(…)`.

@Suppress("UNCHECKED_CAST", "FunctionName", "UnusedReceiverParameter")
fun <A, B, C, D, W : InRequest> Parts.Companion.Tuple4(
    first: Part<A, W>, second: Part<B, W>, third: Part<C, W>, fourth: Part<D, W>,
): Part<Tuple4<A, B, C, D>, W> =
    Record(listOf(first, second, third, fourth), { arrayOf(it.first, it.second, it.third, it.fourth) }) {
        arrow.core.Tuple4(it[0] as A, it[1] as B, it[2] as C, it[3] as D)
    }

@Suppress("UNCHECKED_CAST", "FunctionName", "UnusedReceiverParameter")
fun <A, B, C, D, E, W : InRequest> Parts.Companion.Tuple5(
    first: Part<A, W>, second: Part<B, W>, third: Part<C, W>, fourth: Part<D, W>, fifth: Part<E, W>,
): Part<Tuple5<A, B, C, D, E>, W> =
    Record(listOf(first, second, third, fourth, fifth), { arrayOf(it.first, it.second, it.third, it.fourth, it.fifth) }) {
        arrow.core.Tuple5(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E)
    }

@Suppress("UNCHECKED_CAST", "FunctionName", "UnusedReceiverParameter")
fun <A, B, C, D, E, F, W : InRequest> Parts.Companion.Tuple6(
    first: Part<A, W>, second: Part<B, W>, third: Part<C, W>, fourth: Part<D, W>, fifth: Part<E, W>, sixth: Part<F, W>,
): Part<Tuple6<A, B, C, D, E, F>, W> =
    Record(listOf(first, second, third, fourth, fifth, sixth), { arrayOf(it.first, it.second, it.third, it.fourth, it.fifth, it.sixth) }) {
        arrow.core.Tuple6(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E, it[5] as F)
    }

@Suppress("UNCHECKED_CAST", "FunctionName", "UnusedReceiverParameter")
fun <A, B, C, D, E, F, G, W : InRequest> Parts.Companion.Tuple7(
    first: Part<A, W>, second: Part<B, W>, third: Part<C, W>, fourth: Part<D, W>, fifth: Part<E, W>, sixth: Part<F, W>, seventh: Part<G, W>,
): Part<Tuple7<A, B, C, D, E, F, G>, W> =
    Record(listOf(first, second, third, fourth, fifth, sixth, seventh), { arrayOf(it.first, it.second, it.third, it.fourth, it.fifth, it.sixth, it.seventh) }) {
        arrow.core.Tuple7(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E, it[5] as F, it[6] as G)
    }

@Suppress("UNCHECKED_CAST", "FunctionName", "UnusedReceiverParameter")
fun <A, B, C, D, E, F, G, H, W : InRequest> Parts.Companion.Tuple8(
    first: Part<A, W>, second: Part<B, W>, third: Part<C, W>, fourth: Part<D, W>, fifth: Part<E, W>, sixth: Part<F, W>, seventh: Part<G, W>, eighth: Part<H, W>,
): Part<Tuple8<A, B, C, D, E, F, G, H>, W> =
    Record(listOf(first, second, third, fourth, fifth, sixth, seventh, eighth), { arrayOf(it.first, it.second, it.third, it.fourth, it.fifth, it.sixth, it.seventh, it.eighth) }) {
        arrow.core.Tuple8(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E, it[5] as F, it[6] as G, it[7] as H)
    }

@Suppress("UNCHECKED_CAST", "FunctionName", "UnusedReceiverParameter")
fun <A, B, C, D, E, F, G, H, I, W : InRequest> Parts.Companion.Tuple9(
    first: Part<A, W>, second: Part<B, W>, third: Part<C, W>, fourth: Part<D, W>, fifth: Part<E, W>, sixth: Part<F, W>, seventh: Part<G, W>, eighth: Part<H, W>, ninth: Part<I, W>,
): Part<Tuple9<A, B, C, D, E, F, G, H, I>, W> =
    Record(listOf(first, second, third, fourth, fifth, sixth, seventh, eighth, ninth), { arrayOf(it.first, it.second, it.third, it.fourth, it.fifth, it.sixth, it.seventh, it.eighth, it.ninth) }) {
        arrow.core.Tuple9(it[0] as A, it[1] as B, it[2] as C, it[3] as D, it[4] as E, it[5] as F, it[6] as G, it[7] as H, it[8] as I)
    }
