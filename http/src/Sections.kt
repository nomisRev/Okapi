package http

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString

/** Sender-supplied metadata and uninterpreted bytes. Read incoming bytes once inside the current callback. */
data class FilePart(val filename: String?, val mediaType: MediaType?, val bytes: Flow<ByteString>)

/** A raw multipart section. [bytes] has the same lifetime as the bytes of a [FilePart]. */
data class Section(val name: String, val filename: String?, val mediaType: MediaType?, val bytes: Flow<ByteString>) {
    companion object {
        fun string(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.string, limit)
        fun boolean(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.boolean, limit)
        fun char(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.char, limit)
        fun byte(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.byte, limit)
        fun short(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.short, limit)
        fun int(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.int, limit)
        fun long(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.long, limit)
        fun ubyte(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.ubyte, limit)
        fun ushort(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.ushort, limit)
        fun uint(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.uint, limit)
        fun ulong(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.ulong, limit)
        fun float(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.float, limit)
        fun double(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.double, limit)
        fun uuid(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.uuid, limit)
        fun instant(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.instant, limit)
        fun duration(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.duration, limit)
        inline fun <reified E : Enum<E>> enum(name: String, limit: Long = Body.DEFAULT_LIMIT) = invoke(name, Scalar.enum<E>(), limit)

        /** Read at most [limit] bytes of text per occurrence, even if the whole request is much larger. */
        operator fun <A : Any> invoke(name: String, scalar: Scalar<A>, limit: Long = Body.DEFAULT_LIMIT): SingleSection<A> {
            require(limit > 0) { "A limit of $limit bytes leaves no text to read." }
            return object : SingleSection<A>(
                Doc(In.Field, name, scalar.type, true, limit = limit, constraints = scalar.constraints),
                { section -> scalar.parse(In.Field, name, section.text(limit)) },
                { value ->
                    val text = checked(In.Field, name) { scalar.render(value) }
                    Section(name, null, null, flowOf(text.encodeToByteString()))
                },
            ) {
                override fun validate(rule: Rule<A>) = invoke(name, scalar.validate(rule), limit)
            }
        }

        fun file(name: String): FileSection = FileSection(name)
    }
}

// RFC 7578, 4.4–4.5. A text part can name its charset. Never interpret an explicit file as text.
private suspend fun Section.text(limit: Long): String {
    if (filename != null) throw Rejected(listOf(Problem(In.Field, name, false, "expected text")))
    val data = try {
        Content(bytes).whole(limit).toByteString()
    } catch (_: TooLarge) {
        throw Rejected(listOf(Problem(In.Field, name, false, "more than $limit bytes", Status.ContentTooLarge)))
    }
    return data.decodeText(mediaType?.parameter("charset"))
}

/** The generated cases use the same declaration in both directions. */
open class SectionCodec<A> internal constructor(
    internal val doc: Doc,
    internal val decode: suspend (Section) -> A,
    internal val encode: (A) -> Section,
) {
    @GeneratedApi
    fun <B> readAs(build: (A) -> B): SectionReader<B> = SectionReader(doc) { build(decode(it)) }

    @GeneratedApi
    fun write(value: A): Section = encode(value)
}

/** One occurrence by default. Changing the count leaves the type of each callback unchanged. */
abstract class SingleSection<A> internal constructor(
    doc: Doc, decode: suspend (Section) -> A, encode: (A) -> Section,
) : SectionCodec<A>(doc, decode, encode), Validatable<A, SingleSection<A>> {
    fun maybe(): SectionCodec<A> = occurs(0, 1)

    fun occurs(min: Int = 0, max: Int? = null): SectionCodec<A> {
        require(max == null || max > 0) { "A section must allow at least one occurrence." }
        val count = Repetition(min, max, distinct = false)
        val field = Doc(
            In.Field, doc.name, doc.type, min > 0, limit = doc.limit, streamed = doc.streamed,
            constraints = doc.constraints, occurrences = count.takeUnless { max == 1 }, file = doc.file,
        )
        return SectionCodec(field, decode, encode)
    }
}

class FileSection internal constructor(
    private val name: String, private val size: ByteSize? = null, private val rules: List<Rule<FilePart>> = emptyList(),
) : SingleSection<FilePart>(
    Doc(In.Field, name, "file", true, streamed = true, constraints = rules.constraints() + listOfNotNull(size), file = true),
    { checked(In.Field, name) { rules.check(FilePart(it.filename, it.mediaType, it.bytes)) } },
    { file ->
        checked(In.Field, name) { rules.check(file) }
        Section(name, file.filename, file.mediaType, file.bytes)
    },
) {
    override fun validate(rule: Rule<FilePart>): FileSection = FileSection(name, size, rules + rule)

    /** Check file metadata before starting the transfer. */
    fun validate(reason: String, accepts: (FilePart) -> Boolean): FileSection =
        validate(Rule(Constraint.Custom(reason), reason, accepts))

    /** Checks every byte on read and write, including a file skipped by the handler. */
    fun byteSize(min: Long = 0, max: Long? = null): FileSection {
        val next = ByteSize(min, max)
        return FileSection(name, size?.intersect(next) ?: next, rules)
    }
}

class SectionReader<out A> internal constructor(internal val doc: Doc, internal val decode: suspend (Section) -> A) {
    internal val count = doc.occurrences ?: Repetition(if (doc.required) 1 else 0, 1, distinct = false)
    internal val size = doc.constraints.filterIsInstance<ByteSize>().singleOrNull()
}

class SectionCases<A> @GeneratedApi constructor(
    readers: List<SectionReader<A>>,
    internal val encode: (A) -> Section,
) {
    internal val byName = readers.associateBy { it.doc.name }

    init {
        require(byName.size == readers.size) { "Each multipart case needs a distinct wire name" }
    }
}
