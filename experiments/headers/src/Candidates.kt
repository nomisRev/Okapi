package experiment

import http.Headers
import io.netty.handler.codec.http.HttpHeaders

// Five ways to hold the headers of a message, each with the same four operations of an engine and a handler:
// copy what Netty decoded, look up four headers, build a response of four headers, and write it out.
// Each runs in a JVM of its own (see main.kt), so the JIT sees one candidate at a time.

abstract class Candidate<H>(val name: String, val shape: String) {
    /** What an engine does with every request: copy the fields that Netty decoded. */
    abstract fun copy(wire: HttpHeaders): H

    /** What a handler does: a few lookups, in another case than the wire's. */
    abstract fun lookup(headers: H): Int

    /** What a handler and its parts write: four fields. */
    abstract fun respond(requestId: String): H

    /** What an engine does with every response: go over each field. Here into a sum, so that Netty's own cost is left out. */
    abstract fun write(headers: H): Int

    // The two that the benchmark times, written in each candidate with its own type: a generic `H` that is
    // a value class would be boxed on the way out, and a `Request` holds `Headers` unboxed.

    /** Copies, and keeps the copy where the JIT cannot drop it. */
    abstract fun keep(wire: HttpHeaders)

    /** A whole exchange: copy, look up, respond, write. */
    abstract fun exchange(wire: HttpHeaders): Int

    /** [count] copies, held, for the memory that they keep alive. */
    abstract fun hold(wire: HttpHeaders, count: Int): Any

    // For the behaviour tests: the same questions, by a name as a string.
    abstract fun first(headers: H, name: String): String?
    abstract fun all(headers: H, name: String): List<String>
    abstract fun fields(headers: H): List<Pair<String, String>>
}

// What a handler looks up, written in lowercase: the wire has `Content-Type`.
private const val CT = "content-type"
private const val ACCEPT = "accept"
private const val AUTH = "authorization"
private const val MISSING = "if-none-match"

private fun score(contentType: String?, accept: List<String>, authorization: String?, missing: Boolean): Int =
    (contentType?.length ?: 0) + accept.size + (authorization?.length ?: 0) + if (missing) 1 else 0

// ---- 1. Before issue 3: Netty's `entries()`, then a `Pair` for each.

object Before : Candidate<List<Pair<String, String>>>("before", "List<Pair> from entries()") {
    @Volatile private var kept: List<Pair<String, String>>? = null
    override fun keep(wire: HttpHeaders) { kept = copy(wire) }
    override fun exchange(wire: HttpHeaders): Int {
        val headers = copy(wire)
        return lookup(headers) + write(respond("r-1"))
    }
    class Holder(val headers: List<Pair<String, String>>)
    override fun hold(wire: HttpHeaders, count: Int): Any = arrayOfNulls<Holder>(count).apply { for (i in indices) this[i] = Holder(copy(wire)) }
    override fun copy(wire: HttpHeaders) = wire.entries().map { it.key to it.value }
    override fun lookup(headers: List<Pair<String, String>>) = score(
        first(headers, CT), all(headers, ACCEPT), first(headers, AUTH), headers.any { it.first.equals(MISSING, true) },
    )
    override fun respond(requestId: String): List<Pair<String, String>> = ArrayList<Pair<String, String>>(4).apply {
        add("Content-Type" to "application/json"); add("Cache-Control" to "no-store"); add("ETag" to "\"v1\""); add("X-Request-Id" to requestId)
    }
    override fun write(headers: List<Pair<String, String>>): Int {
        var n = 0
        for ((name, value) in headers) n += name.length + value.length
        return n
    }
    override fun first(headers: List<Pair<String, String>>, name: String) = headers.firstOrNull { it.first.equals(name, true) }?.second
    override fun all(headers: List<Pair<String, String>>, name: String) = headers.filter { it.first.equals(name, true) }.map { it.second }
    override fun fields(headers: List<Pair<String, String>>) = headers
}

// ---- 2. http4k: `List<Pair>`, copied without Netty's entries.

object Pairs : Candidate<List<Pair<String, String>>>("pairs", "List<Pair> (http4k)") {
    @Volatile private var kept: List<Pair<String, String>>? = null
    override fun keep(wire: HttpHeaders) { kept = copy(wire) }
    override fun exchange(wire: HttpHeaders): Int {
        val headers = copy(wire)
        return lookup(headers) + write(respond("r-1"))
    }
    class Holder(val headers: List<Pair<String, String>>)
    override fun hold(wire: HttpHeaders, count: Int): Any = arrayOfNulls<Holder>(count).apply { for (i in indices) this[i] = Holder(copy(wire)) }
    override fun copy(wire: HttpHeaders): List<Pair<String, String>> {
        val list = ArrayList<Pair<String, String>>(wire.size())
        for (field in wire.iteratorCharSequence()) list.add(field.key.toString() to field.value.toString())
        return list
    }
    override fun lookup(headers: List<Pair<String, String>>) = Before.lookup(headers)
    override fun respond(requestId: String) = Before.respond(requestId)
    override fun write(headers: List<Pair<String, String>>) = Before.write(headers)
    override fun first(headers: List<Pair<String, String>>, name: String) = Before.first(headers, name)
    override fun all(headers: List<Pair<String, String>>, name: String) = Before.all(headers, name)
    override fun fields(headers: List<Pair<String, String>>) = headers
}

// ---- 3. Issue 3 as built: one flat list of strings.

object Flat : Candidate<Headers>("flat", "flat List<String> (http.Headers)") {
    // A field of a value-class type holds the list itself, as `Request.headers` does: no box.
    // Every candidate holds its copies in such a `Holder`, which stands for the `Request`.
    class Holder(val headers: Headers)
    @Volatile private var kept: Holder? = null
    override fun keep(wire: HttpHeaders) { kept = Holder(copy(wire)) }
    override fun exchange(wire: HttpHeaders): Int {
        val headers = copy(wire)
        return lookup(headers) + write(respond("r-1"))
    }
    override fun hold(wire: HttpHeaders, count: Int): Any = arrayOfNulls<Holder>(count).apply { for (i in indices) this[i] = Holder(copy(wire)) }
    override fun copy(wire: HttpHeaders): Headers {
        val headers = Headers.Builder(wire.size())
        for (field in wire.iteratorCharSequence()) headers.addUnsafe(field.key.toString(), field.value.toString())
        return headers.build()
    }
    override fun lookup(headers: Headers) = score(headers[CT], headers.all(ACCEPT), headers[AUTH], MISSING in headers)
    override fun respond(requestId: String) = Headers.Builder(4)
        .add("Content-Type", "application/json").add("Cache-Control", "no-store").add("ETag", "\"v1\"").add("X-Request-Id", requestId)
        .build()
    override fun write(headers: Headers): Int {
        var n = 0
        headers.forEach { name, value -> n += name.length + value.length }
        return n
    }
    override fun first(headers: Headers, name: String) = headers[name]
    override fun all(headers: Headers, name: String) = headers.all(name)
    override fun fields(headers: Headers) = List(headers.size) { headers.name(it) to headers.value(it) }
}

// ---- 4. http4s: a field is an object, and its name is a type that compares without case (`CIString`).

/**
 * A header name that is equal to the same name in another case. A plain class, not a value class: custom equality
 * on a value class is ignored on native (issue 3), and on a class it works everywhere. The hash is computed once, as `CIString` does.
 */
class HeaderName(val text: String) {
    private var hash = 0

    override fun equals(other: Any?): Boolean = other is HeaderName && other.text.equals(text, ignoreCase = true)

    override fun hashCode(): Int {
        var h = hash
        if (h == 0) {
            for (c in text) h = 31 * h + c.lowercaseChar().code
            hash = h
        }
        return h
    }

    override fun toString(): String = text

    companion {
        // Constants, as http4s writes `ci"Content-Type"` once: a lookup with one allocates nothing.
        val ContentType = HeaderName("Content-Type")
        val Accept = HeaderName("Accept")
        val Authorization = HeaderName("Authorization")
        val IfNoneMatch = HeaderName("If-None-Match")
        val CacheControl = HeaderName("Cache-Control")
        val ETag = HeaderName("ETag")
        val RequestId = HeaderName("X-Request-Id")
    }
}

class Field(val name: HeaderName, val value: String)

object Fields : Candidate<List<Field>>("fields", "List<Field(HeaderName, String)> (http4s)") {
    @Volatile private var kept: List<Field>? = null
    override fun keep(wire: HttpHeaders) { kept = copy(wire) }
    override fun exchange(wire: HttpHeaders): Int {
        val headers = copy(wire)
        return lookup(headers) + write(respond("r-1"))
    }
    class Holder(val headers: List<Field>)
    override fun hold(wire: HttpHeaders, count: Int): Any = arrayOfNulls<Holder>(count).apply { for (i in indices) this[i] = Holder(copy(wire)) }
    override fun copy(wire: HttpHeaders): List<Field> {
        val list = ArrayList<Field>(wire.size())
        for (field in wire.iteratorCharSequence()) list.add(Field(HeaderName(field.key.toString()), field.value.toString()))
        return list
    }
    private fun first(headers: List<Field>, name: HeaderName): String? {
        for (field in headers) if (field.name == name) return field.value
        return null
    }
    private fun all(headers: List<Field>, name: HeaderName): List<String> {
        var found: ArrayList<String>? = null
        for (field in headers) if (field.name == name) (found ?: ArrayList<String>(2).also { found = it }).add(field.value)
        return found ?: emptyList()
    }
    override fun lookup(headers: List<Field>) = score(
        first(headers, HeaderName.ContentType), all(headers, HeaderName.Accept), first(headers, HeaderName.Authorization),
        first(headers, HeaderName.IfNoneMatch) != null,
    )
    override fun respond(requestId: String): List<Field> = ArrayList<Field>(4).apply {
        add(Field(HeaderName.ContentType, "application/json")); add(Field(HeaderName.CacheControl, "no-store"))
        add(Field(HeaderName.ETag, "\"v1\"")); add(Field(HeaderName.RequestId, requestId))
    }
    override fun write(headers: List<Field>): Int {
        var n = 0
        for (field in headers) n += field.name.text.length + field.value.length
        return n
    }
    override fun first(headers: List<Field>, name: String) = first(headers, HeaderName(name))
    override fun all(headers: List<Field>, name: String) = all(headers, HeaderName(name))
    override fun fields(headers: List<Field>) = headers.map { it.name.text to it.value }
}

// ---- 5. Ktor and Go: a map from a name that compares without case to its values. Lookups hash instead of scanning.

object Multimap : Candidate<LinkedHashMap<HeaderName, ArrayList<String>>>("map", "LinkedHashMap<HeaderName, List<String>> (Ktor, Go)") {
    @Volatile private var kept: LinkedHashMap<HeaderName, ArrayList<String>>? = null
    override fun keep(wire: HttpHeaders) { kept = copy(wire) }
    override fun exchange(wire: HttpHeaders): Int {
        val headers = copy(wire)
        return lookup(headers) + write(respond("r-1"))
    }
    class Holder(val headers: LinkedHashMap<HeaderName, ArrayList<String>>)
    override fun hold(wire: HttpHeaders, count: Int): Any = arrayOfNulls<Holder>(count).apply { for (i in indices) this[i] = Holder(copy(wire)) }
    override fun copy(wire: HttpHeaders): LinkedHashMap<HeaderName, ArrayList<String>> {
        val map = LinkedHashMap<HeaderName, ArrayList<String>>(wire.size() * 2)
        for (field in wire.iteratorCharSequence()) map.getOrPut(HeaderName(field.key.toString())) { ArrayList(1) }.add(field.value.toString())
        return map
    }
    override fun lookup(headers: LinkedHashMap<HeaderName, ArrayList<String>>) = score(
        headers[HeaderName.ContentType]?.first(), headers[HeaderName.Accept] ?: emptyList(), headers[HeaderName.Authorization]?.first(),
        HeaderName.IfNoneMatch in headers,
    )
    override fun respond(requestId: String) = LinkedHashMap<HeaderName, ArrayList<String>>(8).apply {
        getOrPut(HeaderName.ContentType) { ArrayList(1) }.add("application/json")
        getOrPut(HeaderName.CacheControl) { ArrayList(1) }.add("no-store")
        getOrPut(HeaderName.ETag) { ArrayList(1) }.add("\"v1\"")
        getOrPut(HeaderName.RequestId) { ArrayList(1) }.add(requestId)
    }
    override fun write(headers: LinkedHashMap<HeaderName, ArrayList<String>>): Int {
        var n = 0
        for ((name, values) in headers) for (value in values) n += name.text.length + value.length
        return n
    }
    override fun first(headers: LinkedHashMap<HeaderName, ArrayList<String>>, name: String) = headers[HeaderName(name)]?.first()
    override fun all(headers: LinkedHashMap<HeaderName, ArrayList<String>>, name: String): List<String> = headers[HeaderName(name)] ?: emptyList()
    // A map groups the values of a name: the order between names that interleave is lost.
    override fun fields(headers: LinkedHashMap<HeaderName, ArrayList<String>>) = headers.flatMap { (name, values) -> values.map { name.text to it } }
}

val candidates: List<Candidate<*>> = listOf(Before, Pairs, Flat, Fields, Multimap)
