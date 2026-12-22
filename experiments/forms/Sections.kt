package http

import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.*

/** The client may supply a producer. Only sequential operations are exposed to the handler. */
class Multipart<out A>(private val parts: Flow<A>) {
    constructor(vararg parts: A) : this(parts.asFlow())

    suspend fun forEachPart(action: suspend (A) -> Unit) = parts.collect(action)
    suspend fun <B> fold(initial: B, step: suspend (B, A) -> B): B = parts.fold(initial, step)
}

data class FilePart(val filename: String?, val mediaType: MediaType?, val bytes: Flow<ByteString>)

/** One occurrence. The name belongs to the endpoint, even for an unnamed file. */
class SectionCodec<A> internal constructor(
    private val doc: Doc,
    private val decode: suspend (Section) -> A,
    private val encode: (A) -> Section,
) {
    @GeneratedApi
    fun <B> readAs(build: (A) -> B) = SectionReader(doc) { build(decode(it)) }

    @GeneratedApi
    fun write(value: A): Section = encode(value)
}

fun Section.Companion.text(name: String, limit: Long = Body.DEFAULT_LIMIT) = text(name, Scalar.string, limit)

fun <A> Section.Companion.text(name: String, scalar: Scalar<A>, limit: Long = Body.DEFAULT_LIMIT): SectionCodec<A> {
    require(limit > 0)
    return SectionCodec(
        Doc(In.Field, name, scalar.type, false, limit = limit),
        { part ->
            if (part.filename != null) throw Rejected(listOf(Problem(In.Field, name, false, "expected text")))
            val bytes = try {
                Content(part.bytes).whole(limit).toByteString()
            } catch (_: TooLarge) {
                throw Rejected(listOf(Problem(In.Field, name, false, "too large", Status.ContentTooLarge)))
            }
            scalar.parse(In.Field, name, bytes.decodeText(part.mediaType?.parameter("charset")))
        },
        { value -> Section(name, null, null, flowOf(scalar.render(value).encodeToByteString())) },
    )
}

fun Section.Companion.file(name: String): SectionCodec<FilePart> = SectionCodec(
    Doc(In.Field, name, "file", false, streamed = true),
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
