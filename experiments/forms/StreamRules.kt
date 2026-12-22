package http

import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.ByteString

/** A range of byte counts. Applied to payload bytes only. */
data class ByteSize(val min: Long = 0, val max: Long? = null) : Constraint {
    init { require(min >= 0 && (max == null || max >= min)) }

    internal fun check(n: Long, end: Boolean, location: In, name: String, refused: (List<Problem>) -> Exception) {
        if (max != null && n > max) throw refused(listOf(Problem(location, name, false, "more than $max bytes", Status.ContentTooLarge)))
        if (end && n < min) throw refused(listOf(Problem(location, name, false, "fewer than $min bytes")))
    }
}

internal fun Doc.withConstraint(c: Constraint) =
    Doc(location, name, type, required, mediaTypes, limit, streamed, fields, field, constraints + c)

internal fun Flow<ByteString>.measure(
    bounds: ByteSize?, location: In, name: String, refused: (List<Problem>) -> Exception,
): Flow<ByteString> = if (bounds == null) this else flow {
    var total = 0L
    collect { chunk ->
        total += chunk.size
        bounds.check(total, false, location, name, refused)
        emit(chunk)
    }
    bounds.check(total, true, location, name, refused)
}

fun SingleSection<FilePart>.byteSize(min: Long = 0, max: Long? = null) = withBytes(ByteSize(min, max))

fun Body<ByteString>.byteSize(min: Long = 0, max: Long? = null): Body<ByteString> {
    val size = ByteSize(min, max)
    return validate(Rule(size, "invalid byte count") { bytes ->
        size.check(bytes.size.toLong(), true, In.Body, "body", ::Rejected)
        true
    })
}

fun Part<Flow<ByteString>, Anywhere>.byteSize(min: Long = 0, max: Long? = null): Part<Flow<ByteString>, Anywhere> {
    val size = ByteSize(min, max)
    return PartOf(
        listOf(docs.single().withConstraint(size)),
        { input -> read(input).measure(size, In.Body, "body", input.refused) },
        { value, out -> write(value.measure(size, In.Body, "body", ::Rejected), out) },
    )
}

// Apply only to an application-framed stream (NDJSON or SSE). A network chunk has no stable meaning.
fun <A> Part<Flow<A>, Anywhere>.items(
    min: Int = 0, max: Int? = null, reason: String = "invalid item", accepts: (A) -> Boolean = { true },
): Part<Flow<A>, Anywhere> {
    val count = Occurrences.repeated(min, max)
    fun Flow<A>.verify(refused: (List<Problem>) -> Exception): Flow<A> = flow {
        var n = 0L
        collect { item ->
            n++
            if (max != null && n > max) throw refused(listOf(count.problem("body", n, In.Body)!!))
            if (!accepts(item)) throw refused(listOf(Problem(In.Body, "body", false, "item $n: $reason")))
            emit(item)
        }
        count.problem("body", n, In.Body)?.let { throw refused(listOf(it)) }
    }
    return PartOf(
        listOf(docs.single().withConstraint(Constraint.Size(min, max))),
        { input -> read(input).verify(input.refused) },
        { value, out -> write(value.verify(::Rejected), out) },
    )
}
