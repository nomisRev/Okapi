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
 * A name and a value are kept as they are given. What cannot be sent, such as a CR or an LF, is refused by the runtime of the
 * engine: a client's call fails with an [IllegalArgumentException], and a handler's response becomes a 500 (docs/engines.md, H4).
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
    operator fun plus(field: Pair<String, String>): Headers = Headers(flat + field.first + field.second)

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
            flat.add(name)
            flat.add(value)
        }

        /** One more cookie of a request, in its one `Cookie` header (RFC 6265, 5.4). */
        internal fun cookie(name: String, value: String): Builder = apply {
            check(!built) { "This builder has built its headers already." }
            val at = (0 until flat.size step 2).firstOrNull { flat[it].equals("Cookie", ignoreCase = true) }
            if (at == null) add("Cookie", "$name=$value") else flat[at + 1] = "${flat[at + 1]}; $name=$value"
        }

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
        operator fun of(vararg fields: Pair<String, String>): Headers = if (fields.isEmpty()) Empty else Headers(flatten(fields))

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
            if (parameters.isEmpty()) Empty else QueryParameters(flatten(parameters))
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

private fun flatten(fields: Array<out Pair<String, String>>): List<String> {
    val flat = ArrayList<String>(2 * fields.size)
    for ((name, value) in fields) {
        flat.add(name)
        flat.add(value)
    }
    return flat
}

private fun List<String>.fields(between: String): String =
    (0 until size / 2).joinToString(", ", "[", "]") { this[2 * it] + between + this[2 * it + 1] }
