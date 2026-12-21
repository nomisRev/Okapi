package http

import kotlin.jvm.JvmInline

// The headers and the query of a message. Both are fields in order, a name more than once allowed, held as one flat list:
// name, value, name, value, … So an engine fills them without a `Pair` for each field, and reads them back the same way.
// A header name compares without case and a query name with it: each type says which, and nothing outside it compares names.

/**
 * The header fields of a message, in the order they came, with a name more than once allowed.
 * A name compares without case (RFC 9110, 5.1): `headers["content-type"]` finds `Content-Type`. It is kept as it was written.
 *
 * `["Accept" to "application/json"]` makes one. An engine fills a [Builder] and writes with [forEach], so no `Pair` is made there.
 *
 * Two are equal when they have the same fields in the same order, with names in the same case:
 * equality says what goes over the wire, not what a reader of it sees.
 *
 * A CR, an LF or a NUL is taken out of a name and a value when the field is added, as http4k does. On HTTP/1.1 a CR or an LF
 * would end the line of the field, and what follows would be read as another header or as the body (RFC 9110, 5.5):
 * `"/login?next=x\r\nSet-Cookie: …"` in a `Location` stays one field, `/login?next=xSet-Cookie: …`.
 *
 * A value is also trimmed of spaces and tabs at its ends, which are not part of it (RFC 9110, 5.5), as Go and the `Headers`
 * of `fetch` do: `" a\t"` is `a`. A character above U+00FF in a value is refused with an [IllegalArgumentException]: a value is
 * sent as bytes, one for each character from U+0000 to U+00FF (RFC 9110, 5.5, obs-text), and `日本` has no such bytes.
 * `fetch` and Node refuse it as well. `docs/standards.md` compares other frameworks.
 */
@JvmInline
value class Headers private constructor(@PublishedApi internal val flat: List<String>) {
    /** How many fields: a name that comes twice counts twice. */
    val size: Int get() = flat.size / 2

    fun isEmpty(): Boolean = flat.isEmpty()

    fun name(index: Int): String = flat[2 * index]

    fun value(index: Int): String = flat[2 * index + 1]

    /** The first value of [name], `null` when there is none. A header that comes more than once: [all]. */
    operator fun get(name: String): String? = flat.first(name, ignoreCase = true)

    /** Every value of [name], in order. A field that joined values with commas is one value here: see [Parameter.list]. */
    fun all(name: String): List<String> = flat.all(name, ignoreCase = true)

    operator fun contains(name: String): Boolean = flat.first(name, ignoreCase = true) != null

    /** These fields, then those of [other]. */
    operator fun plus(other: Headers): Headers = if (other.isEmpty()) this else if (isEmpty()) other else Headers(flat + other.flat)

    /** These fields, then this one: `headers + ("WWW-Authenticate" to "Bearer")`. */
    operator fun plus(field: Pair<String, String>): Headers = Headers(flat + stripped(field.first) + fieldValue(field.second))

    /** These fields, without any of [name]. */
    fun without(name: String): Headers = if (name !in this) this else Headers(flat.without(name, ignoreCase = true))

    inline fun forEach(action: (name: String, value: String) -> Unit) {
        for (i in 0 until flat.size / 2) action(flat[2 * i], flat[2 * i + 1])
    }

    /** `[Accept: application/json, X-Trace: t1]` */
    override fun toString(): String = flat.fields(": ")

    /** Fields added one after the other, for an engine that copies them from the wire. */
    class Builder(size: Int = 8) {
        private val flat = ArrayList<String>(2 * size)
        private var built = false

        fun add(name: String, value: String): Builder = apply {
            check(!built) { "This builder has built its headers already." }
            flat.add(stripped(name))
            flat.add(fieldValue(value))
        }

        /**
         * For an engine: a field as its decoder read it from the wire, added without the scan of [add]. A decoder never yields
         * a CR, an LF or a NUL in one: Netty's refuses every control character but a tab, and a `Headers` of `fetch` cannot hold them.
         * A field that the engine did not read from the wire goes through [add].
         */
        fun addUnsafe(name: String, value: String): Builder = apply {
            check(!built) { "This builder has built its headers already." }
            flat.add(name)
            flat.add(value)
        }

        // Fields of a `Headers` hold no CR, LF or NUL already: [add] strips them, and [addUnsafe] takes only what a decoder refused them in.
        fun addAll(headers: Headers): Builder = apply {
            check(!built) { "This builder has built its headers already." }
            flat.addAll(headers.flat)
        }

        /** The headers, once: the list is handed over and not copied, so nothing can be added after. */
        fun build(): Headers {
            built = true
            return if (flat.isEmpty()) Empty else Headers(flat)
        }
    }

    companion {
        val Empty: Headers = Headers([])

        /** For a literal: `headers = ["Accept" to "application/json"]`. */
        operator fun of(vararg fields: Pair<String, String>): Headers = if (fields.isEmpty()) Empty else Headers(flatten(fields, ::stripped, ::fieldValue))

        /** Whether two header names are the same name: they compare without case (RFC 9110, 5.1). */
        fun sameName(one: String, other: String): Boolean = one.equals(other, ignoreCase = true)

        /** One spelling for every case of a header name, for a key that is hashed: two names are [sameName] when these are equal. */
        internal fun key(name: String): String = name.lowercase()
    }
}

/**
 * The query of a request, in the order of its target, with a name more than once allowed. A name compares with case: `page` is not `Page`.
 * The names and the values are as they are after unescaping: `?q=a%20b` has the value `a b`.
 *
 * `["page" to "2"]` makes one. Equality is that of [Headers]: the same parameters in the same order.
 */
@JvmInline
value class QueryParameters private constructor(@PublishedApi internal val flat: List<String>) {
    /** How many parameters: a name that comes twice counts twice. */
    val size: Int get() = flat.size / 2

    fun isEmpty(): Boolean = flat.isEmpty()

    fun name(index: Int): String = flat[2 * index]

    fun value(index: Int): String = flat[2 * index + 1]

    /** The first value of [name], `null` when there is none. A parameter that comes more than once: [all]. */
    operator fun get(name: String): String? = flat.first(name, ignoreCase = false)

    /** Every value of [name], in order. */
    fun all(name: String): List<String> = flat.all(name, ignoreCase = false)

    operator fun contains(name: String): Boolean = flat.first(name, ignoreCase = false) != null

    /** These parameters, then those of [other]. */
    operator fun plus(other: QueryParameters): QueryParameters =
        if (other.isEmpty()) this else if (isEmpty()) other else QueryParameters(flat + other.flat)

    /** These parameters, then this one. */
    operator fun plus(parameter: Pair<String, String>): QueryParameters = QueryParameters(flat + parameter.first + parameter.second)

    /** These parameters, without any of [name]. */
    fun without(name: String): QueryParameters = if (name !in this) this else QueryParameters(flat.without(name, ignoreCase = false))

    inline fun forEach(action: (name: String, value: String) -> Unit) {
        for (i in 0 until flat.size / 2) action(flat[2 * i], flat[2 * i + 1])
    }

    /** `[page=2, size=10]`, unescaped. */
    override fun toString(): String = flat.fields("=")

    /** Parameters added one after the other, for an engine that reads them from the target. */
    class Builder(size: Int = 4) {
        private val flat = ArrayList<String>(2 * size)
        private var built = false

        fun add(name: String, value: String): Builder = apply {
            check(!built) { "This builder has built its query already." }
            flat.add(name)
            flat.add(value)
        }

        fun addAll(query: QueryParameters): Builder = apply { query.forEach(::add) }

        /** The query, once: the list is handed over and not copied, so nothing can be added after. */
        fun build(): QueryParameters {
            built = true
            return if (flat.isEmpty()) Empty else QueryParameters(flat)
        }
    }

    companion {
        val Empty: QueryParameters = QueryParameters([])

        /** For a literal: `query = ["page" to "2"]`. */
        operator fun of(vararg parameters: Pair<String, String>): QueryParameters =
            if (parameters.isEmpty()) Empty else QueryParameters(flatten(parameters, { it }, { it }))
    }
}

// The one place where names are compared: for a header with `ignoreCase`, for the query without.

private fun List<String>.first(name: String, ignoreCase: Boolean): String? {
    var i = 0
    while (i < size) {
        if (this[i].equals(name, ignoreCase)) return this[i + 1]
        i += 2
    }
    return null
}

private fun List<String>.all(name: String, ignoreCase: Boolean): List<String> {
    var found: ArrayList<String>? = null
    var i = 0
    while (i < size) {
        if (this[i].equals(name, ignoreCase)) (found ?: ArrayList<String>(2).also { found = it }).add(this[i + 1])
        i += 2
    }
    return found ?: emptyList()
}

private fun List<String>.without(name: String, ignoreCase: Boolean): List<String> {
    val kept = ArrayList<String>(size)
    var i = 0
    while (i < size) {
        if (!this[i].equals(name, ignoreCase)) {
            kept.add(this[i])
            kept.add(this[i + 1])
        }
        i += 2
    }
    return kept
}

private inline fun flatten(fields: Array<out Pair<String, String>>, eachName: (String) -> String, eachValue: (String) -> String): List<String> {
    val flat = ArrayList<String>(2 * fields.size)
    for ((name, value) in fields) {
        flat.add(eachName(name))
        flat.add(eachValue(value))
    }
    return flat
}

private fun Char.endsALine(): Boolean = this == '\r' || this == '\n' || this == '\u0000'

/**
 * [text] without CR, LF and NUL. No regex: one pass finds the first, and a text without any, which is nearly every text,
 * is returned as it is, without a copy. The query needs none of this: [Request.target] escapes what it writes.
 */
internal fun stripped(text: String): String {
    var i = 0
    if (text.length < 32) {
        // Most fields that a handler writes are short: one loop, with one comparison for a character that is not a control.
        while (i < text.length && (text[i] >= '\u000E' || !text[i].endsALine())) i++
        if (i == text.length) return text
    } else {
        // `indexOf` is an intrinsic on the JVM, which compares many characters at once: three of them beat one loop.
        if (text.indexOf('\r') < 0 && text.indexOf('\n') < 0 && text.indexOf('\u0000') < 0) return text
        while (!text[i].endsALine()) i++
    }
    val kept = StringBuilder(text.length - 1).append(text, 0, i)
    for (j in i + 1 until text.length) if (!text[j].endsALine()) kept.append(text[j])
    return kept.toString()
}

/**
 * [text] as the value of a field: [stripped], without the spaces and tabs at its ends (RFC 9110, 5.5), and refused when a
 * character is above U+00FF. A value that needs none of it, which is nearly every value, is returned as it is, without a copy.
 */
internal fun fieldValue(text: String): String {
    if (plain(text)) return trimmed(text)
    for (c in text) require(c <= '\u00FF') { "A header value is sent as Latin-1, which has no U+${c.code.toString(16).uppercase()}." }
    return trimmed(stripped(text))
}

// Whether every character is from U+000E to U+00FF: one unsigned comparison each. Below may be a CR, an LF or a NUL,
// and above is refused. No `indexOf` can ask "above U+00FF", so this is a loop on every platform: on the JVM about 0.6 ns
// a character (540 ns for a token of 907), where the three `indexOf` of [stripped] took 110 ns (issue 18).
private fun plain(text: String): Boolean {
    for (i in 0 until text.length) if ((text[i].code - 0x0E).toUInt() > 0xF1u) return false
    return true
}

// Without the spaces and tabs at the ends: the text itself when there are none.
private fun trimmed(text: String): String {
    var start = 0
    var end = text.length
    while (start < end && (text[start] == ' ' || text[start] == '\t')) start++
    while (end > start && (text[end - 1] == ' ' || text[end - 1] == '\t')) end--
    return if (start == 0 && end == text.length) text else text.substring(start, end)
}

private fun List<String>.fields(between: String): String =
    (0 until size / 2).joinToString(", ", "[", "]") { this[2 * it] + between + this[2 * it + 1] }
