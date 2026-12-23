package http

import kotlin.random.Random

// Generated input for laws that hold for every input (issue 42). Our own, not kotest-property, which brings in a lot.
// A law that fails says its seed, the input, and a smaller input that fails too: give the seed to `forAll` to run it again,
// and keep the input as a fixed case.

/** A way to make a value of [A] at random, and smaller values of one that failed. */
internal class Gen<A>(val next: (Random) -> A, val shrink: (A) -> List<A> = { emptyList() }) {
    fun <B> map(to: (A) -> B): Gen<B> = Gen({ to(next(it)) })

    companion object {
        fun <A> constant(value: A): Gen<A> = Gen({ value })

        fun <A> oneOf(vararg gens: Gen<A>): Gen<A> = Gen({ gens[it.nextInt(gens.size)].next(it) })

        fun <A> element(values: List<A>): Gen<A> = Gen({ values[it.nextInt(values.size)] })

        fun int(range: IntRange): Gen<Int> = Gen({ it.nextInt(range.first, range.last + 1) }, { n -> listOf(range.first, n / 2).filter { it in range && it < n }.distinct() })

        /** Text of up to [max] pieces of [piece], each a character or more: a code point, or an escape. Shrinks by halves and by pieces. */
        fun string(piece: Gen<String>, max: Int = 12): Gen<String> = Gen(
            { random -> buildString { repeat(random.nextInt(max + 1)) { append(piece.next(random)) } } },
            ::shrinkString,
        )

        fun <A> list(element: Gen<A>, max: Int = 6): Gen<List<A>> = Gen(
            { random -> List(random.nextInt(max + 1)) { element.next(random) } },
            { list -> shrinkList(list, element.shrink) },
        )

        fun <A, B> pair(first: Gen<A>, second: Gen<B>): Gen<Pair<A, B>> = Gen(
            { first.next(it) to second.next(it) },
            { [a, b] -> first.shrink(a).map { it to b } + second.shrink(b).map { a to it } },
        )
    }
}

/** Characters that mean something in a URL or in its escapes, and some that are not ASCII. */
internal val TROUBLE: List<String> =
    listOf("%", "/", "?", "#", "[", "]", ":", "@", "+", ".", "\\", " ", "&", "=", ";", ",", "\u007F", "\u0000", "é", "😀", "\uFFFD", "\uFEFF", "%2", "%41", "%zz", "%C3%A9")

internal val UNRESERVED: List<String> = (('a'..'z') + ('A'..'Z') + ('0'..'9') + listOf('-', '.', '_', '~')).map(Char::toString)

/** Any Unicode scalar value: a code point that is not a surrogate. */
internal val scalar: Gen<String> = Gen({ random ->
    val code = when (random.nextInt(4)) {
        0 -> random.nextInt(0x20, 0x7F)
        1 -> random.nextInt(0, 0x800)
        2 -> random.nextInt(0x800, 0x10000).let { if (it in 0xD800..0xDFFF) it - 0x800 else it }
        else -> random.nextInt(0x10000, 0x110000)
    }
    codePoint(code)
})

/** Any UTF-16 code unit, lone surrogates included: text that no one would send, for laws that hold for any string. */
internal val unit: Gen<String> = Gen({ random -> random.nextInt(0x10000).toChar().toString() })

/** A piece of text that is often one that matters. */
internal val piece: Gen<String> = Gen.oneOf(Gen.element(TROUBLE), Gen.element(UNRESERVED), scalar)

internal fun codePoint(code: Int): String =
    if (code < 0x10000) code.toChar().toString()
    else (code - 0x10000).let { charArrayOf((0xD800 + (it shr 10)).toChar(), (0xDC00 + (it and 0x3FF)).toChar()).concatToString() }

private fun shrinkString(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    // By code points, so that a shrunk text has no lone surrogate that the original did not have.
    val points = buildList {
        var index = 0
        while (index < text.length) {
            val end = if (text[index].isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) index + 2 else index + 1
            add(text.substring(index, end))
            index = end
        }
    }
    return shrinkList(points, { emptyList() }).map { it.joinToString("") }
}

private fun <A> shrinkList(list: List<A>, element: (A) -> List<A>): List<List<A>> = buildList {
    if (list.isEmpty()) return@buildList
    add(emptyList())
    if (list.size > 1) {
        add(list.subList(0, list.size / 2))
        add(list.subList(list.size / 2, list.size))
    }
    for (index in list.indices) add(list.filterIndexed { i, _ -> i != index })
    for (index in list.indices) for (smaller in element(list[index])) add(list.toMutableList().also { it[index] = smaller })
}

/** How many inputs a law is given in one run. */
internal const val RUNS: Int = 500

/**
 * Checks [law] for [runs] values of [gen]. [law] fails by throwing, as an assertion does.
 * On a failure: the seed, the input, and the smallest input found that fails too.
 */
internal fun <A> forAll(gen: Gen<A>, runs: Int = RUNS, seed: Long = Random.nextLong(), law: (A) -> Unit) {
    val random = Random(seed)
    repeat(runs) {
        val value = gen.next(random)
        val failure = failure(value, law) ?: return@repeat
        var smallest = value
        var cause = failure
        var steps = 0
        while (steps < 1_000) {
            val next = gen.shrink(smallest).firstNotNullOfOrNull { candidate -> failure(candidate, law)?.let { candidate to it } } ?: break
            smallest = next.first
            cause = next.second
            steps++
        }
        throw AssertionError("A law fails, seed $seed.\n  input:    ${show(value)}\n  smallest: ${show(smallest)}\n  ${cause.message}", cause)
    }
}

private fun <A> failure(value: A, law: (A) -> Unit): Throwable? =
    try {
        law(value)
        null
    } catch (failure: Throwable) {
        failure
    }

/** A value with every character that is not printable ASCII escaped, so that a failure can be copied into a test. */
internal fun show(value: Any?): String = buildString {
    for (char in value.toString()) if (char in ' '..'~') append(char) else append("\\u").append(char.code.toString(16).uppercase().padStart(4, '0'))
}
