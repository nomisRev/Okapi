package http.cache.experiment.write

import http.*
import http.cache.*

fun ifMatch() = TagPart("If-Match")
fun ifNoneMatch() = TagPart("If-None-Match")

class TagPart internal constructor(private val name: String) : Part<EntityTags, InRequest> {
    override val docs = Header.string(name).docs
    override fun read(message: Incoming): EntityTags {
        val lines = message.headers.all(name)
        // RFC 6585, 3. This endpoint opts into requiring a precondition.
        if (lines.isEmpty()) {
            val reason = if (name == "If-Match") "required. Supply the resource's current strong ETag in If-Match and retry."
            else "required. Supply $name and retry."
            throw Rejected([Problem(In.Header, name, true, reason, Status.PreconditionRequired)])
        }
        return EntityTags.read(lines) ?: throw Rejected([Problem(In.Header, name, false, "expected entity tags or *")])
    }

    override fun write(value: EntityTags, message: Outgoing) { message.headers.add(name, value.toString()) }

    fun optional(): Part<EntityTags?, InRequest> = PartOf(
        docs.notRequired(),
        { message -> if (name in message.headers) read(message) else null },
        { value, out -> if (value != null) write(value, out) },
    )
}
