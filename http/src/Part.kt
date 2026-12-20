package http

import kotlin.enums.enumEntries
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.uuid.Uuid

// Layer 1: a part is one piece of a message, read and written by the same value.
// A part is spelled as the place it sits in, the type, and the name: `Query.int("page")`.

/** A value that fits in one string: a segment of a path, a query value, a header value. */
class Scalar<A> internal constructor(
    val type: String,
    val parse: (String) -> A,
    val render: (A) -> String,
    // [parse] without the exception: the value, or [Refused]. A router asks it of a segment that may be another path,
    // where a capture that does not parse is common and an exception records its stack. `null` for a scalar of your own:
    // then [accepts] catches. [Refused] and not `null`, since a transform can read a segment as `null`.
    internal val tryParse: ((String) -> Any?)?,
) {
    constructor(type: String, parse: (String) -> A, render: (A) -> String) : this(type, parse, render, null)

    /**
     * The same string, seen as another type: `Scalar.string.transform(::Owner, Owner::value)`.
     * [to] may throw [IllegalArgumentException] to refuse a value, so a `require` in the class does it.
     * What is written is read back when `to(from(b)) == b`.
     */
    fun <B> transform(to: (A) -> B, from: (B) -> A): Scalar<B> = Scalar(
        type,
        { to(parse(it)) },
        { render(from(it)) },
        tryParse?.let { inner ->
            { text ->
                val value = inner(text)
                @Suppress("UNCHECKED_CAST")
                if (value === Refused) Refused else try {
                    to(value as A)
                } catch (_: IllegalArgumentException) {
                    Refused
                }
            }
        },
    )

    @Deprecated("A scalar is parsed and rendered, so $BOTH_DIRECTIONS", level = DeprecationLevel.ERROR)
    fun <B> map(to: (A) -> B): Scalar<B> = throw UnsupportedOperationException()

    /** The types of the standard library that fit in one string. The message of a value that does not parse is the same on every platform. */
    companion object {
        val string: Scalar<String> = Scalar("string", { it }, { it }, { it })
        val boolean: Scalar<Boolean> = of("boolean", "a boolean") { it.toBooleanStrictOrNull() }
        val char: Scalar<Char> = of("character", "one character") { it.singleOrNull() }

        // A number is read in the one spelling that it is written in: ASCII digits, a `-` for a negative, and no leading zero.
        // `toIntOrNull` alone also takes `+12`, `012` and digits of other scripts, so `/users/12` would have four spellings.
        val byte: Scalar<Byte> = of("byte", "a byte") { if (integer(it, signed = true)) it.toByteOrNull() else null }
        val short: Scalar<Short> = of("short", "a short") { if (integer(it, signed = true)) it.toShortOrNull() else null }
        val int: Scalar<Int> = of("integer", "an integer") { if (integer(it, signed = true)) it.toIntOrNull() else null }
        val long: Scalar<Long> = of("long", "a long") { if (integer(it, signed = true)) it.toLongOrNull() else null }
        val ubyte: Scalar<UByte> = of("unsigned byte", "an unsigned byte") { if (integer(it, signed = false)) it.toUByteOrNull() else null }
        val ushort: Scalar<UShort> = of("unsigned short", "an unsigned short") { if (integer(it, signed = false)) it.toUShortOrNull() else null }
        val uint: Scalar<UInt> = of("unsigned integer", "an unsigned integer") { if (integer(it, signed = false)) it.toUIntOrNull() else null }
        val ulong: Scalar<ULong> = of("unsigned long", "an unsigned long") { if (integer(it, signed = false)) it.toULongOrNull() else null }

        // A fraction is a JSON number (RFC 8259, 6), and finite: not `NaN`, `Infinity`, `1d`, `0x1p3` or ` 1`.
        // A JSON number is a number to `toDouble` on every platform, so it is called without the screening of `toDoubleOrNull`,
        // which is a regular expression on the JVM: the grammar costs nothing then.
        val float: Scalar<Float> = of("float", "a float") { if (number(it)) it.toFloat().takeIf(Float::isFinite) else null }
        val double: Scalar<Double> = of("double", "a double") { if (number(it)) it.toDouble().takeIf(Double::isFinite) else null }

        /**
         * `123e4567-e89b-12d3-a456-426614174000`, in either case: a UUID is written in lowercase and read in any (RFC 9562, 4).
         * The 32 digits without dashes are not its text, and are refused.
         */
        val uuid: Scalar<Uuid> = of("uuid", "a UUID") { Uuid.parseHexDashOrNull(it) }

        /** ISO 8601: `2026-12-19T10:15:30Z` */
        val instant: Scalar<Instant> = of("instant", "an instant") { Instant.parseOrNull(it) }

        /** ISO 8601: `PT1H30M` */
        val duration: Scalar<Duration> = Scalar(
            "duration",
            { Duration.parseIsoStringOrNull(it) ?: throw IllegalArgumentException("\"$it\" is not a duration") },
            { it.toIsoString() },
            { Duration.parseIsoStringOrNull(it) ?: Refused },
        )

        /** An enum, by the name of its entry: `Scalar.enum<Sort>()`. */
        inline fun <reified E : Enum<E>> enum(): Scalar<E> = enum(enumEntries<E>())

        fun <E : Enum<E>> enum(entries: List<E>): Scalar<E> = Scalar(
            entries.joinToString(" | ") { it.name },
            { text -> entries.firstOrNull { it.name == text } ?: throw IllegalArgumentException("\"$text\" is not one of ${entries.joinToString { it.name }}") },
            { it.name },
            { text -> entries.firstOrNull { it.name == text } ?: Refused },
        )

        /** `0`, or a digit from 1 to 9 and more digits, after a `-` when [signed]. `-0` is not one: `0` is written `0`. */
        private fun integer(text: String, signed: Boolean): Boolean {
            val start = if (signed && text.startsWith('-')) 1 else 0
            if (start == text.length) return false
            if (text[start] == '0') return text.length == 1
            for (index in start until text.length) if (text[index] !in '0'..'9') return false
            return true
        }

        /** `-? (0 | [1-9][0-9]*) (. [0-9]+)? ([eE] [+-]? [0-9]+)?` */
        private fun number(text: String): Boolean {
            var index = 0
            fun digits(): Int {
                val start = index
                while (index < text.length && text[index] in '0'..'9') index++
                return index - start
            }
            if (index < text.length && text[index] == '-') index++
            if (index < text.length && text[index] == '0') index++ else if (digits() == 0) return false
            if (index < text.length && text[index] == '.') {
                index++
                if (digits() == 0) return false
            }
            if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
                index++
                if (index < text.length && (text[index] == '+' || text[index] == '-')) index++
                if (digits() == 0) return false
            }
            return index == text.length
        }

        private fun <A : Any> of(type: String, what: String, parse: (String) -> A?): Scalar<A> =
            Scalar(type, { parse(it) ?: throw IllegalArgumentException("\"$it\" is not $what") }, { it.toString() }, { parse(it) ?: Refused })
    }
}

enum class In { Path, Query, Header, Body }

/** What a part says about itself, for documentation and for the checks made when an endpoint is created. */
class Doc(
    val location: In,
    val name: String,
    val type: String,
    val required: Boolean,
    /** Of a body: the media types that it can be in, the preferred one first. */
    val mediaTypes: List<MediaType> = emptyList(),
    /** Of a body that is read whole: the most bytes that are read of it, when the body says so itself. */
    val limit: Long? = null,
    /** Of a body: it is read as it arrives, and not whole. */
    val streamed: Boolean = false,
)

/**
 * One thing wrong with a message. [status] is what HTTP calls it: [Status.BadRequest], or [Status.ContentTooLarge]
 * for a body that is too large and [Status.UnsupportedMediaType] for one of another media type.
 */
class Problem(val location: In, val name: String, val missing: Boolean, val reason: String, val status: Status = Status.BadRequest) {
    val message: String get() = if (location == In.Body) "body: $reason" else "${location.name.lowercase()} '$name': $reason"
}

/** A message that cannot be read. It carries every problem, not only the first one. */
class Rejected(val problems: List<Problem>) : Exception(problems.joinToString("; ") { it.message })

/** A message as a part reads it. */
class Incoming internal constructor(
    val captures: Map<String, String>,
    val query: QueryParameters,
    val headers: Headers,
    val body: Content,
    // What a stream throws for an element that cannot be read. By then `read` has returned:
    // a server answers it as a request that cannot be read, and a client gets a [Rejected].
    internal val refused: (List<Problem>) -> Exception,
) {
    constructor(captures: Map<String, String>, query: QueryParameters, headers: Headers, body: Content) : this(captures, query, headers, body, ::Rejected)

    internal fun with(body: Content): Incoming = Incoming(captures, query, headers, body, refused)
}

/**
 * A message as a part writes it. [accept] is what the other side said that it reads, in its `Accept` headers:
 * a response is written for the request that asked for it.
 */
class Outgoing(val accept: List<String> = emptyList()) {
    val captures: MutableMap<String, String> = LinkedHashMap()
    val query: QueryParameters.Builder = QueryParameters.Builder()
    val headers: Headers.Builder = Headers.Builder()
    var body: Content = Content.Empty
}

/** Where a part can travel. A part for [Anywhere] can be used where a part for a request is asked. */
sealed interface InRequest

sealed interface Anywhere : InRequest

/**
 * A piece of a message that carries an [A]. [W] says where it can travel:
 * `Part<A, InRequest>` only in a request, `Part<A, Anywhere>` in a response as well.
 *
 * A part reads back what it writes. It reads and writes the same [A], so [transform] changes its type in both
 * directions. In a record, `Parts.TheClass(…)`, each part reads its own piece of the message, and none depends
 * on the value of another: every problem of a message is reported, and the documentation needs no request.
 */
interface Part<A, out W : InRequest> {
    val docs: List<Doc>

    /** Throws [Rejected] when the message does not hold an [A]. */
    fun read(message: Incoming): A

    fun write(value: A, message: Outgoing)
}

internal class PartOf<A, W : InRequest>(
    override val docs: List<Doc>,
    private val reader: (Incoming) -> A,
    private val writer: (A, Outgoing) -> Unit,
) : Part<A, W> {
    override fun read(message: Incoming): A = reader(message)
    override fun write(value: A, message: Outgoing) = writer(value, message)
}

/** What [Scalar.tryParse] gives for a string that is not a value. */
internal object Refused

internal fun Scalar<*>.accepts(raw: String): Boolean {
    val tryParse = tryParse ?: return try {
        parse(raw).let { true }
    } catch (_: IllegalArgumentException) {
        false
    }
    return tryParse(raw) !== Refused
}

internal fun <A> Scalar<A>.parse(location: In, name: String, raw: String?): A {
    raw ?: throw Rejected(listOf(Problem(location, name, true, "missing")))
    return try {
        parse(raw)
    } catch (e: IllegalArgumentException) {
        throw Rejected(listOf(Problem(location, name, false, e.message ?: "invalid")))
    }
}

/** Absent is not an error for an optional part. Present and wrong still is. */
internal inline fun <A> orElse(absent: () -> A, read: () -> A): A = try {
    read()
} catch (e: Rejected) {
    if (e.problems.all { it.missing }) absent() else throw e
}

internal val Doc.label: String get() = if (location == In.Body) "body" else "${location.name.lowercase()} $name"

/**
 * The members of one line of a header that is a list (RFC 9110, 5.6.1): the line is cut at each comma that is not inside a quoted string,
 * and a member that is empty is none. The quotes stay with their member: they are part of an entity tag.
 */
internal fun members(line: String): List<String> {
    val members = ArrayList<String>()
    var start = 0
    var quoted = false
    var index = 0
    while (index < line.length) {
        when (line[index]) {
            '\\' -> if (quoted) index++
            '"' -> quoted = !quoted
            ',' -> if (!quoted) {
                members += line.substring(start, index)
                start = index + 1
            }
        }
        index++
    }
    members += line.substring(start)
    return members.map { it.trim() }.filter { it.isNotEmpty() }
}

internal fun List<Doc>.notRequired() = map { Doc(it.location, it.name, it.type, false, it.mediaTypes, it.limit, it.streamed) }

/** A query parameter or a header: one named string. It can be [optional], have a [default], or come more than once as a [list]. */
class Parameter<A, out W : InRequest> internal constructor(
    private val location: In,
    val name: String,
    private val scalar: Scalar<A>,
) : Part<A, W> {
    override val docs: List<Doc> get() = listOf(Doc(location, name, scalar.type, true))

    private fun values(message: Incoming): List<String> =
        if (location == In.Query) message.query.all(name) else message.headers.all(name)

    // A header that comes more than once can arrive as one, with its values after each other and a comma between them:
    // a proxy may do that, and `fetch` always does. So the values of a list are cut there. A query is never joined.
    private fun listed(message: Incoming): List<String> = if (location == In.Query) values(message) else values(message).flatMap(::members)

    private fun add(value: A, message: Outgoing) {
        if (location == In.Query) message.query.add(name, scalar.render(value)) else message.headers.add(name, scalar.render(value))
    }

    override fun read(message: Incoming): A {
        val values = values(message)
        if (values.size > 1) throw Rejected(listOf(Problem(location, name, false, "has ${values.size} values, and one is expected")))
        return scalar.parse(location, name, values.firstOrNull())
    }

    override fun write(value: A, message: Outgoing) = add(value, message)

    /**
     * Every value of this name, in the order of the message: `?tag=a&tag=b`.
     * No value is the empty list, and the empty list sends none.
     *
     * A header is sent as a line for each value, and HTTP lets anyone on the way join those lines with a comma: `fetch` always does.
     * So a line is read as the values between its commas, and a value of a header with a comma in it is two, unless it is in quotes: `"a,b"`.
     */
    fun list(): Part<List<A>, W> = PartOf(
        listOf(Doc(location, name, "list of ${scalar.type}", false)),
        { message ->
            val problems = ArrayList<Problem>()
            val read = listed(message).mapNotNull { value ->
                try {
                    scalar.parse(location, name, value)
                } catch (e: Rejected) {
                    problems += e.problems
                    null
                }
            }
            if (problems.isEmpty()) read else throw Rejected(problems)
        },
        { values, message -> for (value in values) add(value, message) },
    )

    /** As [list], without the order and without a value twice. */
    fun set(): Part<Set<A>, W> = list().transform({ it.toSet() }, { it.toList() })

    /** The same parameter, seen as another type. It is still a parameter, so it can be [optional] or have a [default]. */
    fun <B> transform(to: (A) -> B, from: (B) -> A): Parameter<B, W> = Parameter(location, name, scalar.transform(to, from))
}

/** A place whose values have a name: the query, the headers. It has a function for each scalar of the standard library. */
sealed class Parameters<out W : InRequest>(private val location: In) {
    /** With a scalar of your own: `Query("since", myDate)`. */
    operator fun <A> invoke(name: String, scalar: Scalar<A>): Parameter<A, W> = Parameter(location, name, scalar)

    fun string(name: String): Parameter<String, W> = invoke(name, Scalar.string)
    fun boolean(name: String): Parameter<Boolean, W> = invoke(name, Scalar.boolean)
    fun char(name: String): Parameter<Char, W> = invoke(name, Scalar.char)
    fun byte(name: String): Parameter<Byte, W> = invoke(name, Scalar.byte)
    fun short(name: String): Parameter<Short, W> = invoke(name, Scalar.short)
    fun int(name: String): Parameter<Int, W> = invoke(name, Scalar.int)
    fun long(name: String): Parameter<Long, W> = invoke(name, Scalar.long)
    fun ubyte(name: String): Parameter<UByte, W> = invoke(name, Scalar.ubyte)
    fun ushort(name: String): Parameter<UShort, W> = invoke(name, Scalar.ushort)
    fun uint(name: String): Parameter<UInt, W> = invoke(name, Scalar.uint)
    fun ulong(name: String): Parameter<ULong, W> = invoke(name, Scalar.ulong)
    fun float(name: String): Parameter<Float, W> = invoke(name, Scalar.float)
    fun double(name: String): Parameter<Double, W> = invoke(name, Scalar.double)
    fun uuid(name: String): Parameter<Uuid, W> = invoke(name, Scalar.uuid)
    fun instant(name: String): Parameter<Instant, W> = invoke(name, Scalar.instant)
    fun duration(name: String): Parameter<Duration, W> = invoke(name, Scalar.duration)

    /** An enum, by the name of its entry: `Query.enum<Sort>("sort")`. */
    inline fun <reified E : Enum<E>> enum(name: String): Parameter<E, W> = invoke(name, Scalar.enum<E>())
}

object Query : Parameters<InRequest>(In.Query)

object Header : Parameters<Anywhere>(In.Header)

// `optional` and `default` exist only where absence means something: not on a capture, not on a record,
// and not on a part that is already optional.

/** Absent is `null`, and `null` is not sent. */
fun <A : Any, W : InRequest> Parameter<A, W>.optional(): Part<A?, W> =
    PartOf(docs.notRequired(), { orElse({ null }) { read(it) } }, { value, out -> if (value != null) write(value, out) })

/** Absent is [value], and [value] is not sent. */
fun <A, W : InRequest> Parameter<A, W>.default(value: A): Part<A, W> =
    PartOf(docs.notRequired(), { orElse({ value }) { read(it) } }, { it, out -> if (it != value) write(it, out) })

// The two below are never called: a wrong use resolves to them, and their message is what the compiler then says.

@Deprecated(
    "Only a query parameter, a header or a body can be optional. A capture of the path is never absent, and neither is a record or a part that is optional already.",
    level = DeprecationLevel.ERROR,
)
fun <A, W : InRequest> Part<A, W>.optional(): Part<A?, W> = throw UnsupportedOperationException()

@Deprecated(
    "Only a query parameter or a header can have a default, and it comes in place of optional().",
    level = DeprecationLevel.ERROR,
)
fun <A, W : InRequest> Part<A, W>.default(value: A): Part<A, W> = throw UnsupportedOperationException()

/**
 * The same part, seen as another type: `Query.string("owner").transform(::Owner, Owner::value)`.
 * A part reads and writes, so it takes both directions, and that is why it is not called `map`.
 * The wire and the documentation stay as they are.
 *
 * [to] may throw [IllegalArgumentException] to refuse a value, and the message is then malformed.
 * What is written is read back when `to(from(b)) == b`.
 */
fun <A, B, W : InRequest> Part<A, W>.transform(to: (A) -> B, from: (B) -> A): Part<B, W> = PartOf(
    docs,
    { message ->
        val value = read(message)
        try {
            to(value)
        } catch (e: IllegalArgumentException) {
            throw Rejected(docs.map { Problem(it.location, it.name, false, e.message ?: "invalid") })
        }
    },
    { value, out -> write(from(value), out) },
)

/** The end of the message of each `map` below, which a `map { … }` written out of habit resolves to. */
internal const val BOTH_DIRECTIONS = "its type changes in both directions: transform(to, from)."

/** Never called: `map` resolves to it, and its message is what the compiler then says. */
@Deprecated("A part reads and writes, so $BOTH_DIRECTIONS", level = DeprecationLevel.ERROR)
fun <A, B, W : InRequest> Part<A, W>.map(to: (A) -> B): Part<B, W> = throw UnsupportedOperationException()

/** A part that is not on the wire. */
internal fun <A> constant(value: A): Part<A, Anywhere> = PartOf(emptyList(), { value }, { _, _ -> })
