package http

import kotlinx.coroutines.flow.*
import kotlinx.io.bytestring.ByteString

internal fun Doc.withConstraint(c: Constraint) =
    Doc(location, name, type, required, mediaTypes, limit, streamed, constraints + c, occurrences, fields, field)

internal fun Flow<ByteString>.measure(
    bounds: ByteSize?, location: In, name: String, refused: (List<Problem>) -> Exception,
): Flow<ByteString> = if (bounds == null) this else flow {
    var total = 0L
    collect { chunk ->
        total += chunk.size
        bounds.check(total, false, refused, location, name)
        emit(chunk)
    }
    bounds.check(total, true, refused, location, name)
}

fun SingleSection<FilePart>.byteSize(min: Long = 0, max: Long? = null) = withBytes(ByteSize(min, max))
