package io.github.nomisrev.config

import arrow.core.nonEmptyListOf
import arrow.core.raise.Raise
import arrow.core.raise.context.raise
import http.HttpClient
import http.Request
import http.Status
import http.chunks
import kotlinx.io.bytestring.ByteStringBuilder
import kotlinx.io.bytestring.append
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.coroutines.cancellation.CancellationException

// Never include a request, response or exception message in a configuration problem.
context(_: Raise<Problems>)
internal suspend inline fun <A> acquire(provider: String, read: () -> A): A = try {
    read()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    raise(nonEmptyListOf(Problem.UnavailableSource(provider)))
}

context(_: Raise<Problems>)
internal fun malformed(provider: String): Nothing = raise(nonEmptyListOf(Problem.Malformed(provider)))

context(_: Raise<Problems>)
internal fun JsonObject.text(field: String, provider: String): String =
    (get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: malformed(provider)

context(_: Raise<Problems>)
internal suspend fun HttpClient.read(provider: String, request: Request, limit: Int): JsonObject {
    require(limit > 0) { "A secret response limit must be positive" }
    val bytes = acquire(provider) {
        exchange(request) { response ->
            if (response.status != Status.Ok) raise(nonEmptyListOf(Problem.UnavailableSource(provider)))
            val buffer = ByteStringBuilder()
            response.body.chunks().collect { chunk ->
                if (chunk.size > limit - buffer.size) malformed(provider)
                buffer.append(chunk)
            }
            buffer.toByteString().toByteArray()
        }
    }
    // RFC 8259, 8.1. A replacement character could silently change a credential.
    val text = try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        malformed(provider)
    }
    val root = try {
        Json.parseToJsonElement(text)
    } catch (_: SerializationException) {
        malformed(provider)
    }
    return root as? JsonObject ?: malformed(provider)
}
