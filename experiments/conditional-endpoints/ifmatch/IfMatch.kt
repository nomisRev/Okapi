package http.cache.experiment.write

import http.*
import http.cache.*

/** A present If-Match. Null validators mean no resource. Validators() means an existing untagged one. */
class IfMatch private constructor(private val tags: EntityTags?) {
    constructor(first: EntityTag, vararg more: EntityTag) : this(EntityTags(first, *more))

    // RFC 9110, 13.1.1. Existence for *, strong comparison for every tag.
    fun matches(current: Validators?): Boolean =
        current != null && tags?.matches(current.tag, strong = true) == true

    /** A wildcard is never an empty set of candidates. A weak-only list has zero strong candidates. */
    fun <T> fold(onAny: () -> T, onStrongTags: (List<EntityTag>) -> T): T =
        if (tags === EntityTags.Any) onAny() else onStrongTags(tags?.tags.orEmpty().filterNot { it.weak })

    override fun toString(): String = tags?.toString().orEmpty()
    override fun equals(other: Any?) = other is IfMatch && tags?.tags == other.tags?.tags
    override fun hashCode() = tags?.tags.hashCode()

    companion {
        val Any = IfMatch(EntityTags.Any)
        val None = IfMatch(null)
        internal fun read(lines: List<String>) = IfMatch(parseTags("If-Match", lines))
    }
}

// RFC 9110, 5.6.1 and 13.1.1–2. A present #entity-tag may have zero members.
// Reuse the read parser for quotes, embedded commas, repeated lines and the wildcard.
private fun parseTags(name: String, lines: List<String>): EntityTags? {
    if (lines.all { line -> line.all { it == ' ' || it == '\t' || it == ',' } }) return null
    return EntityTags.read(lines) ?: throw Rejected([Problem(In.Header, name, false, "expected entity tags or *")])
}

fun ifMatch() = IfMatchPart()

class IfMatchPart internal constructor() : Part<IfMatch, InRequest> {
    override val docs = Header.string("If-Match").docs

    override fun read(message: Incoming): IfMatch {
        val lines = message.headers.all("If-Match")
        // Opting into this required part asks for a precondition. RFC 6585, 3.
        if (lines.isEmpty()) throw Rejected([Problem(In.Header, "If-Match", true, "required", Status.PreconditionRequired)])
        return IfMatch.read(lines)
    }

    override fun write(value: IfMatch, message: Outgoing) {
        message.headers.add("If-Match", value.toString())
    }

    fun optional(): Part<IfMatch?, InRequest> = PartOf(
        docs.notRequired(),
        { message -> if ("If-Match" in message.headers) read(message) else null },
        { value, out -> if (value != null) write(value, out) },
    )
}

// A separate optional field for the PUT example. A matching If-Match alone does not grant a write.
// RFC 9110, 13.1.2 and 13.2.2. Empty If-None-Match is equivalent to no exclusion.
fun ifNoneMatch(): Part<EntityTags?, InRequest> = PartOf(
    Header.string("If-None-Match").optional().docs,
    { message -> parseTags("If-None-Match", message.headers.all("If-None-Match")) },
    { tags, out -> if (tags != null) out.headers.add("If-None-Match", tags.toString()) },
)

fun EntityTags.weaklyMatches(current: Validators?): Boolean =
    current != null && matches(current.tag, strong = false)
