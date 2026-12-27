package http

import kotlin.enums.enumEntries
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.uuid.Uuid

// Layer 1: a part is one piece of a message, read and written by the same value.
// A part is spelled as the place it sits in, the type, and the name: `Query.int("page")`.

/** A value that fits in one string, in a path, a query, a header or a form. */
class Scalar<A> internal constructor(
    val type: String,
    private val parser: (String) -> A,
    private val renderer: (A) -> String,
    // [parse] without the exception: the value, or [Refused]. A router asks it of a segment that may be another path,
    // where a capture that does not parse is common and an exception records its stack. `null` for a scalar of your own:
    // then [accepts] catches. [Refused] and not `null`, since a transform can read a segment as `null`.
    private val fast: ((String) -> Any?)?,
    private val prior: List<Constraint> = [],
    private val rules: List<Rule<A>> = [],
    original: Scalar<*>? = null,
    val schema: Schema = original?.schema ?: Schema.Primitive(Schema.Type.String),
    private val wireConstraints: List<Constraint>? = null,
) : Validatable<A, Scalar<A>> {
    // Rules and transforms narrow the values, but the router still orders captures by their wire type.
    internal val original: Scalar<*> = original ?: this
    val parse: (String) -> A = if (rules.isEmpty()) parser else { text -> rules.check(parser(text)) }
    val render: (A) -> String = if (rules.isEmpty()) renderer else { value -> renderer(rules.check(value)) }
    internal val tryParse = if (rules.isEmpty()) fast else fast?.let { it.checkedParse(rules::check) }
    internal val constraints = prior + rules.constraints()

    internal fun doc(location: In, name: String, description: String? = null, limit: Long? = null) =
        Doc(location, name, type, true, limit = limit, constraints = constraints, schema = schema,
            description = description, wireConstraints = wireConstraints)

    override fun validate(rule: Rule<A>): Scalar<A> =
        Scalar(type, parser, renderer, fast, prior, rules + rule, original, wireConstraints = wireConstraints)

    constructor(type: String, schema: Schema, parse: (String) -> A, render: (A) -> String) :
        this(type, parse, render, null, schema = schema)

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
        tryParse?.checkedParse(to),
        constraints, original = original, wireConstraints = wireConstraints ?: constraints,
    )

    @Deprecated("A scalar is parsed and rendered, so $BOTH_DIRECTIONS", level = DeprecationLevel.ERROR)
    fun <B> map(to: (A) -> B): Scalar<B> = throw UnsupportedOperationException()

    /** The types of the standard library that fit in one string. The message of a value that does not parse is the same on every platform. */
    companion object {
        val string: Scalar<String> = Scalar("string", { it }, { it }, { it })
        val boolean: Scalar<Boolean> = of("boolean", "a boolean", Schema.Primitive(Schema.Type.Boolean)) { it.toBooleanStrictOrNull() }
        val char: Scalar<Char> = of("character", "one character") { it.singleOrNull() }

        val byte: Scalar<Byte> = of("byte", "a byte", Schema.Primitive(Schema.Type.Integer)) { it.toByteOrNull() }
        val short: Scalar<Short> = of("short", "a short", Schema.Primitive(Schema.Type.Integer)) { it.toShortOrNull() }
        val int: Scalar<Int> = of("integer", "an integer", Schema.Primitive(Schema.Type.Integer, "int32")) { it.toIntOrNull() }
        val long: Scalar<Long> = of("long", "a long", Schema.Primitive(Schema.Type.Integer, "int64")) { it.toLongOrNull() }
        val ubyte: Scalar<UByte> = of("unsigned byte", "an unsigned byte", Schema.Primitive(Schema.Type.Integer, unsigned = true)) { it.toUByteOrNull() }
        val ushort: Scalar<UShort> = of("unsigned short", "an unsigned short", Schema.Primitive(Schema.Type.Integer, unsigned = true)) { it.toUShortOrNull() }
        val uint: Scalar<UInt> = of("unsigned integer", "an unsigned integer", Schema.Primitive(Schema.Type.Integer, unsigned = true)) { it.toUIntOrNull() }
        val ulong: Scalar<ULong> = of("unsigned long", "an unsigned long", Schema.Primitive(Schema.Type.Integer, unsigned = true)) { it.toULongOrNull() }
        val float: Scalar<Float> = of("float", "a float", Schema.Primitive(Schema.Type.Number, "float")) { it.toFloatOrNull() }
        val double: Scalar<Double> = of("double", "a double", Schema.Primitive(Schema.Type.Number, "double")) { it.toDoubleOrNull() }

        /**
         * `123e4567-e89b-12d3-a456-426614174000`, in either case: a UUID is written in lowercase and read in any (RFC 9562, 4).
         * The 32 digits without dashes are not its text, and are refused.
         */
        val uuid: Scalar<Uuid> = of("uuid", "a UUID", Schema.Primitive(Schema.Type.String, "uuid")) { Uuid.parseHexDashOrNull(it) }

        /** ISO 8601: `2026-12-19T10:15:30Z` */
        val instant: Scalar<Instant> = of("instant", "an instant", Schema.Primitive(Schema.Type.String, "date-time")) { Instant.parseOrNull(it) }

        /** ISO 8601: `PT1H30M` */
        val duration: Scalar<Duration> = Scalar(
            "duration",
            { Duration.parseIsoStringOrNull(it) ?: throw IllegalArgumentException("\"$it\" is not a duration") },
            { it.toIsoString() },
            { Duration.parseIsoStringOrNull(it) ?: Refused },
            schema = Schema.Primitive(Schema.Type.String, "duration"),
        )

        /** An enum, by the name of its entry: `Scalar.enum<Sort>()`. */
        inline fun <reified E : Enum<E>> enum(): Scalar<E> = enum(enumEntries<E>())

        fun <E : Enum<E>> enum(entries: List<E>): Scalar<E> = Scalar(
            entries.joinToString(" | ") { it.name },
            { text -> entries.firstOrNull { it.name == text } ?: throw IllegalArgumentException("\"$text\" is not one of ${entries.joinToString { it.name }}") },
            { it.name },
            { text -> entries.firstOrNull { it.name == text } ?: Refused },
            schema = Schema.Enumeration(entries.map { it.name }),
        )

        private fun <A : Any> of(type: String, what: String, schema: Schema = Schema.Primitive(Schema.Type.String), parse: (String) -> A?): Scalar<A> =
            Scalar(type, { parse(it) ?: throw IllegalArgumentException("\"$it\" is not $what") }, { it.toString() }, { parse(it) ?: Refused }, schema = schema)
    }
}

enum class In { Path, Query, Header, Cookie, Body, Field }

/** What a part says about itself, for documentation and for the checks made when an endpoint is created. */
data class Doc(
    val location: In,
    val name: String,
    val type: String,
    val required: Boolean,
    /** Of a body: the media types that it can be in, the preferred one first. */
    val mediaTypes: List<MediaType> = [],
    /** The explicit read ceiling in bytes for this body or text section. */
    val limit: Long? = null,
    /** Of a body: it is read as it arrives, and not whole. */
    val streamed: Boolean = false,
    /** Of the value itself. For a repeated name, these apply to each member. */
    val constraints: List<Constraint> = [],
    /** For a repeated parameter or a multipart section. */
    val occurrences: Repetition? = null,
    /** The fields of a form body, in declaration order. */
    val fields: List<Doc> = [],
    /** Whether this field carries a file, even when the sender omits its filename. */
    val file: Boolean = false,
    val schema: Schema = if (file) Schema.Binary else Schema.Any,
    val description: String? = null,
    /** Rendered as it would appear on the wire. */
    val default: String? = null,
    /** Alternate formats may have a different descriptor or discriminator. */
    val mediaSchemas: Map<MediaType, Schema> = emptyMap(),
    /** The format inside the data field of a server-sent event. */
    val eventDataType: MediaType? = null,
    /** Whether the stream exposes the event name, ID and retry delay alongside the data. */
    val eventMetadata: Boolean = false,
    /** Rules before the first transform. Null when all [constraints] apply on the wire. */
    val wireConstraints: List<Constraint>? = null,
    /** Rules for each representation when a body offers more than one. */
    val mediaConstraints: Map<MediaType, List<Constraint>> = emptyMap(),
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

    // Only a multipart form's inner message holds files. Its text fields travel in its own query.
    internal var files: Map<String, List<Upload>> = emptyMap()
    internal var finishMultipart: (suspend () -> Unit)? = null

    internal fun with(body: Content): Incoming = Incoming(captures, query, headers, body, refused)
}

/**
 * A message as a part writes it. [accept] is what the other side said that it reads, in its `Accept` headers:
 * a response is written for the request that asked for it.
 */
class Outgoing(val accept: List<String> = []) {
    val captures: MutableMap<String, String> = LinkedHashMap()
    val query: QueryParameters.Builder = QueryParameters.Builder()
    val headers: Headers.Builder = Headers.Builder()
    var body: Content = Content.Empty
    internal var files: Map<String, List<Upload>> = emptyMap()
    // Only documentation needs the rendered form fields before they become bytes.
    internal var inspectForm: ((Outgoing) -> Unit)? = null
}

/** A part travels in a message or inside a form. Records can be built in either place. */
sealed interface Place

sealed interface InRequest : Place

sealed interface Anywhere : InRequest

/** A multipart field, either text or a file. */
sealed interface InMultipart : Place

/** A text field can go in either a URL-encoded form or a multipart form. */
sealed interface InForm : InMultipart

/**
 * A piece of a message that carries an [A]. [W] says where it can travel:
 * `Part<A, InRequest>` only in a request, `Part<A, Anywhere>` in a response as well.
 *
 * A part reads back what it writes. It reads and writes the same [A], so [transform] changes its type in both
 * directions. In a record, `Parts.TheClass(…)`, each part reads its own piece of the message, and none depends
 * on the value of another: every problem of a message is reported, and the documentation needs no request.
 */
interface Part<A, out W : Place> {
    val docs: List<Doc>

    /** Throws [Rejected] when the message does not hold an [A]. */
    fun read(message: Incoming): A

    fun write(value: A, message: Outgoing)
}

internal fun <A> Part<A, *>.written(
    value: A, accept: List<String> = [], inspectForm: ((Outgoing) -> Unit)? = null,
): Outgoing = Outgoing(accept).also {
    it.inspectForm = inspectForm
    write(value, it)
}

internal class PartOf<A, W : Place>(
    override val docs: List<Doc>,
    private val reader: (Incoming) -> A,
    private val writer: (A, Outgoing) -> Unit,
) : Part<A, W> {
    override fun read(message: Incoming): A = reader(message)
    override fun write(value: A, message: Outgoing) = writer(value, message)
}

/** What [Scalar.tryParse] gives for a string that is not a value. */
internal object Refused

private fun <A, B> ((String) -> Any?).checkedParse(to: (A) -> B): (String) -> Any? = { text ->
    val value = this(text)
    @Suppress("UNCHECKED_CAST")
    if (value === Refused) Refused else try {
        to(value as A)
    } catch (_: IllegalArgumentException) {
        Refused
    }
}

internal fun Scalar<*>.accepts(raw: String): Boolean {
    val tryParse = tryParse ?: return try {
        parse(raw).let { true }
    } catch (_: IllegalArgumentException) {
        false
    }
    return tryParse(raw) !== Refused
}

internal fun <A> Scalar<A>.parse(location: In, name: String, raw: String?): A {
    raw ?: throw Rejected([Problem(location, name, true, "missing")])
    return try {
        parse(raw)
    } catch (e: IllegalArgumentException) {
        throw Rejected([Problem(location, name, false, e.message ?: "invalid")])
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
 * With `;` as [separator], the parameters of one member (RFC 9110, 5.6.6).
 */
internal fun members(line: String, separator: Char = ','): List<String> {
    val members = ArrayList<String>()
    var start = 0
    var quoted = false
    var index = 0
    while (index < line.length) {
        when (line[index]) {
            '\\' -> if (quoted) index++
            '"' -> quoted = !quoted
            separator -> if (!quoted) {
                members += line.substring(start, index)
                start = index + 1
            }
        }
        index++
    }
    members += line.substring(start)
    return members.map { it.trim() }.filter { it.isNotEmpty() }
}

internal fun List<Doc>.notRequired() = map {
    it.copy(required = false)
}

/** One named string in a query, a header or a form. It can be [nullable], have a [default], or come more than once as a [list]. */
class Parameter<A, out W : Place> internal constructor(
    private val location: In,
    val name: String,
    internal val scalar: Scalar<A>,
    private val description: String? = null,
) : Part<A, W>, Validatable<A, Parameter<A, W>> {
    init {
        require(location != In.Cookie || cookieName(name)) { "The name of a cookie is a token (RFC 6265, 4.1.1), and this is `$name`." }
    }

    override fun validate(rule: Rule<A>): Parameter<A, W> = Parameter(location, name, scalar.validate(rule), description)

    fun description(text: String): Parameter<A, W> = Parameter(location, name, scalar, text)

    override val docs: List<Doc> get() = [scalar.doc(location, name, description)]

    private fun values(message: Incoming): List<String> = when (location) {
        In.Header -> message.headers.all(name)
        In.Cookie -> cookiePairs(message.headers).mapNotNull { [cookie, value] -> value.takeIf { cookie == name } }
        else -> message.query.all(name)
    }

    // A header that comes more than once can arrive as one, with its values after each other and a comma between them:
    // a proxy may do that, and `fetch` always does. A query or a form keeps its values separate.
    private fun listed(message: Incoming): List<String> = if (location == In.Header) values(message).flatMap(::members) else values(message)

    private fun add(value: A, message: Outgoing) {
        val raw = checked(location, name) { scalar.render(value) }
        when (location) {
            In.Header -> message.headers.add(name, raw)
            In.Cookie -> {
                // A `;` in a value would be the start of another cookie (RFC 6265, 4.1.1).
                require(cookieValue(raw)) { "The value of the cookie $name has a character that a cookie cannot carry (RFC 6265, 4.1.1)." }
                message.headers.cookie(name, raw)
            }
            else -> message.query.add(name, raw)
        }
    }

    override fun read(message: Incoming): A {
        val values = values(message)
        // Of a cookie that comes twice the first is the one (RFC 6265, 5.4): a browser sends both when two paths have the name.
        if (values.size > 1 && location != In.Cookie) throw Rejected([Problem(location, name, false, "has ${values.size} values, and one is expected")])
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
    fun list(min: Int = 0, max: Int? = null): Part<List<A>, W> =
        repeated(Repetition(min, max, distinct = false)) { it }

    /** As [list], counting only distinct decoded values. */
    fun set(min: Int = 0, max: Int? = null): Part<Set<A>, W> =
        repeated(Repetition(min, max, distinct = true)) { it.toSet() }

    private fun <C : Collection<A>> repeated(count: Repetition, collect: (List<A>) -> C): Part<C, W> {
        fun decode(members: List<String>): C {
            val problems = ArrayList<Problem>()
            val values = ArrayList<A>()
            for (raw in members) {
                try {
                    values.add(scalar.parse(location, name, raw))
                } catch (e: Rejected) {
                    problems += e.problems
                }
            }
            if (problems.isNotEmpty()) throw Rejected(problems)
            return collect(values).also { count.check(location, name, it.size) }
        }

        val checkHeaders = location == In.Header && (count.min > 0 || count.max != null || scalar.constraints.isNotEmpty())
        val doc = docs.single().copy(
            type = "list of ${scalar.type}", required = count.min > 0, occurrences = count,
            schema = Schema.Array(scalar.schema, count.distinct),
        )
        return PartOf(
            [doc],
            { message -> decode(listed(message)) },
            { values, message ->
                if (checkHeaders) {
                    // A rendered line may contain several members or none (RFC 9110, 5.6.1).
                    val lines = values.map { checked(location, name) { scalar.render(it) } }
                    val members = lines.flatMap(::members)
                    if (members == lines) count.check(location, name, values.size)
                    else decode(members)
                    for (line in lines) message.headers.add(name, line)
                } else {
                    count.check(location, name, values.size)
                    for (value in values) add(value, message)
                }
            },
        )
    }

    /** The same parameter, seen as another type. It is still a parameter, so it can be [optional] or have a [default]. */
    fun <B> transform(to: (A) -> B, from: (B) -> A): Parameter<B, W> = Parameter(location, name, scalar.transform(to, from), description)
}

/** A query, headers, cookies or a form, with a function for each scalar of the standard library. */
sealed class Parameters<out W : Place>(private val location: In) {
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
fun <A : Any, W : Place> Parameter<A, W>.optional(): Part<A?, W> =
    PartOf(docs.notRequired(), { orElse({ null }) { read(it) } }, { value, out -> if (value != null) write(value, out) })

/** Absence gives null. An invalid or duplicate value is still an error. */
fun <A : Any, W : Place> Parameter<A, W>.nullable(): Part<A?, W> = optional()

/** Absent is [value], and [value] is not sent. Check a constrained default once at declaration. */
fun <A, W : Place> Parameter<A, W>.default(value: A): Part<A, W> {
    val doc = docs.single().copy(required = false, default = scalar.render(value))
    return PartOf([doc], { orElse({ value }) { read(it) } }, { it, out -> if (it != value) write(it, out) })
}

// The two below are never called: a wrong use resolves to them, and their message is what the compiler then says.

@Deprecated(
    "Only a query parameter, a header, a field or a body can be optional. A capture of the path is never absent, and neither is a record or a part that is optional already.",
    level = DeprecationLevel.ERROR,
)
fun <A, W : Place> Part<A, W>.optional(): Part<A?, W> = throw UnsupportedOperationException()

@Deprecated(
    "Only a query parameter, a header or a text field can have a default, and it comes in place of optional().",
    level = DeprecationLevel.ERROR,
)
fun <A, W : Place> Part<A, W>.default(value: A): Part<A, W> = throw UnsupportedOperationException()

/**
 * The same part, seen as another type: `Query.string("owner").transform(::Owner, Owner::value)`.
 * A part reads and writes, so it takes both directions, and that is why it is not called `map`.
 * The wire and the documentation stay as they are.
 *
 * [to] may throw [IllegalArgumentException] to refuse a value, and the message is then malformed.
 * What is written is read back when `to(from(b)) == b`.
 */
fun <A, B, W : Place> Part<A, W>.transform(to: (A) -> B, from: (B) -> A): Part<B, W> = PartOf(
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
fun <A, B, W : Place> Part<A, W>.map(to: (A) -> B): Part<B, W> = throw UnsupportedOperationException()

/** A part that is not on the wire. */
internal fun <A> constant(value: A): Part<A, Anywhere> = PartOf([], { value }, { _, _ -> })
