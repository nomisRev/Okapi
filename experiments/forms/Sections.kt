package http

import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.*

/** The client may supply a producer. Only sequential operations are exposed to the handler. */
class Multipart<out A> private constructor(private val parts: Flow<A>, internal val known: List<A>?) {
    constructor(parts: Flow<A>) : this(parts, null)
    constructor(vararg parts: A) : this(parts.asFlow(), parts.asList())

    suspend fun forEachPart(action: suspend (A) -> Unit) = parts.collect(action)
    suspend fun <B> fold(initial: B, step: suspend (B, A) -> B): B = parts.fold(initial, step)
}

data class FilePart(val filename: String?, val mediaType: MediaType?, val bytes: Flow<ByteString>)

/** One occurrence. The name belongs to the endpoint, even for an unnamed file. */
open class SectionCodec<A> internal constructor(
    private val doc: Doc,
    private val decode: suspend (Section) -> A,
    private val encode: (A) -> Section,
) {
    @GeneratedApi
    fun <B> readAs(build: (A) -> B) = SectionReader(doc) { build(decode(it)) }

    @GeneratedApi
    fun write(value: A): Section = encode(value)
}

/** Only a bare declaration can choose a multiplicity. The value in each case stays A. */
class SingleSection<A> internal constructor(
    private val doc: Doc,
    private val decode: suspend (Section) -> A,
    private val encode: (A) -> Section,
) : SectionCodec<A>(doc, decode, encode), Validatable<A, SingleSection<A>> {
    internal fun withBytes(size: ByteSize): SingleSection<A> {
        require(doc.constraints.none { it is ByteSize })
        return SingleSection(doc.withConstraint(size), decode, encode)
    }

    override fun validate(rule: Rule<A>) = SingleSection(
        doc.withConstraint(rule.constraint),
        { section -> checked(In.Field, doc.name) { decode(section).also(rule::check) } },
        { value: A -> checked(In.Field, doc.name) { encode(value.also(rule::check)) } },
    )

    fun maybe(): SectionCodec<A> = occurs(0, 1)

    fun occurs(min: Int = 0, max: Int? = null): SectionCodec<A> {
        val count = when {
            min == 0 && max == 1 -> Occurrences.Optional
            min == 1 && max == 1 -> Occurrences.One
            else -> Occurrences.repeated(min, max)
        }
        return SectionCodec(doc.withCount(count), decode, encode)
    }
}

fun Section.Companion.string(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.string, limit)
fun Section.Companion.boolean(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.boolean, limit)
fun Section.Companion.char(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.char, limit)
fun Section.Companion.byte(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.byte, limit)
fun Section.Companion.short(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.short, limit)
fun Section.Companion.int(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.int, limit)
fun Section.Companion.long(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.long, limit)
fun Section.Companion.ubyte(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.ubyte, limit)
fun Section.Companion.ushort(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.ushort, limit)
fun Section.Companion.uint(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.uint, limit)
fun Section.Companion.ulong(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.ulong, limit)
fun Section.Companion.float(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.float, limit)
fun Section.Companion.double(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.double, limit)
fun Section.Companion.uuid(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.uuid, limit)
fun Section.Companion.instant(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.instant, limit)
fun Section.Companion.duration(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.duration, limit)
inline fun <reified E : Enum<E>> Section.Companion.enum(name: String) = invoke(name, Scalar.enum<E>())

operator fun <A : Any> Section.Companion.invoke(
    name: String, scalar: Scalar<A>, limit: Long = Body.DEFAULT_LIMIT,
): SingleSection<A> {
    require(limit > 0)
    return SingleSection(
        Doc(In.Field, name, scalar.type, true, limit = limit, field = FieldShape(scalar.kind(), Occurrences.One),
            constraints = scalar.constraints),
        { part ->
            if (part.filename != null) throw Rejected(listOf(Problem(In.Field, name, false, "expected text")))
            val bytes = try {
                Content(part.bytes).whole(limit).toByteString()
            } catch (_: TooLarge) {
                throw Rejected(listOf(Problem(In.Field, name, false, "too large", Status.ContentTooLarge)))
            }
            scalar.parse(In.Field, name, bytes.decodeText(part.mediaType?.parameter("charset")))
        },
        { value -> checked(In.Field, name) { Section(name, null, null, flowOf(scalar.render(value).encodeToByteString())) } },
    )
}

fun Section.Companion.file(name: String): SingleSection<FilePart> = SingleSection(
    Doc(In.Field, name, "file", true, streamed = true, field = FieldShape(FieldKind.File, Occurrences.One)),
    { FilePart(it.filename, it.mediaType, it.bytes) },
    { Section(name, it.filename, it.mediaType, it.bytes) },
)

class SectionReader<out A> internal constructor(internal val doc: Doc, internal val decode: suspend (Section) -> A)

class SectionCases<A> @GeneratedApi constructor(
    readers: List<SectionReader<A>>,
    internal val encode: (A) -> Section,
) {
    internal val byName = readers.associateBy { it.doc.name }

    init {
        require(byName.size == readers.size) { "Each multipart case needs a distinct wire name" }
    }
}

// RFC 7578, 5.2. Dispatch every occurrence in order. Skip undeclared names like the bounded form.
fun <A : Any> multipartStream(cases: SectionCases<A>): Part<Multipart<A>, InRequest> = streamSections(
    cases.byName.values.map { it.doc },
    { part -> cases.byName[part.name]?.decode?.invoke(part) },
    cases.encode,
)
