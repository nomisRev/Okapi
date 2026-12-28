package http.cache

import http.*
import kotlin.time.Clock
import kotlin.time.Instant

/** A list of tags or the existence test '*'. RFC 9110, 13.1.1–2. */
class EntityTags private constructor(private val tags: List<EntityTag>) {
    constructor(first: EntityTag, vararg others: EntityTag) : this(listOf(first) + others)

    internal fun matches(tag: EntityTag?, strong: Boolean): Boolean = tags.isEmpty() || tag != null &&
        tags.any { if (strong) it.stronglyMatches(tag) else it.weaklyMatches(tag) }

    override fun toString(): String = if (tags.isEmpty()) "*" else tags.joinToString(", ")

    companion {
        val Any = EntityTags([])

        // Opaque tags can contain commas. Backslashes are literal, unlike a quoted-string (RFC 9110, 8.8.3).
        internal fun read(fields: List<String>): EntityTags? {
            if (fields.isEmpty()) return null
            val line = fields.joinToString(",")
            if (line.trim() == "*") return Any
            val tags = buildList {
                var start = 0
                var quoted = false
                for (i in 0..line.length) {
                    if (i < line.length && line[i] == '"') quoted = !quoted
                    if (i == line.length || !quoted && line[i] == ',') {
                        val value = line.substring(start, i).trim()
                        if (value.isNotEmpty()) add(EntityTag.parse(value) ?: return null)
                        start = i + 1
                    }
                }
            }
            return if (tags.isEmpty()) null else EntityTags(tags)
        }
    }
}

enum class Decision { Proceed, NotModified, PreconditionFailed }

/** Preconditions for GET or HEAD. Evaluate after authorization, existence and representation selection. */
class Conditions(
    val ifMatch: EntityTags? = null,
    val ifUnmodifiedSince: Instant? = null,
    val ifNoneMatch: EntityTags? = null,
    val ifModifiedSince: Instant? = null,
    val control: CacheControl? = null,
) {
    // RFC 9110, 13.2.2. Each tag condition takes precedence over its corresponding date.
    fun evaluate(validators: Validators): Decision {
        val modified = validators.lastModified?.epochSeconds
        if (ifMatch != null) {
            if (!ifMatch.matches(validators.tag, strong = true)) return Decision.PreconditionFailed
        } else if (ifUnmodifiedSince != null && modified != null && modified > ifUnmodifiedSince.epochSeconds)
            return Decision.PreconditionFailed
        if (ifNoneMatch != null) {
            if (ifNoneMatch.matches(validators.tag, strong = false)) return Decision.NotModified
        } else if (ifModifiedSince != null && modified != null && modified <= ifModifiedSince.epochSeconds)
            return Decision.NotModified
        return Decision.Proceed
    }

    /** Render from the same snapshot that supplied the validators, only on a 200. */
    inline fun <A> respond(metadata: CacheMetadata, render: () -> A): Conditional<A> =
        when (evaluate(metadata.validators)) {
            Decision.Proceed -> Conditional.Found(render(), metadata)
            Decision.NotModified -> Conditional.NotModified(metadata)
            Decision.PreconditionFailed -> Conditional.PreconditionFailed
        }

    internal fun write(headers: Headers.Builder, includeControl: Boolean = true) {
        ifMatch?.let { headers.add("If-Match", it.toString()) }
        ifUnmodifiedSince?.let { headers.add("If-Unmodified-Since", it.httpDate()) }
        ifNoneMatch?.let { headers.add("If-None-Match", it.toString()) }
        ifModifiedSince?.let { headers.add("If-Modified-Since", it.httpDate()) }
        if (includeControl) control?.let { headers.add("Cache-Control", it.toString()) }
    }

    companion {
        fun revalidate(validators: Validators): Conditions = Conditions(
            ifNoneMatch = validators.tag?.let { EntityTags(it) }, ifModifiedSince = validators.lastModified,
            control = CacheControl.NoCache,
        )

        // Ignore malformed conditions on reads (RFC 9110, 2.4 and 13.1.3–4).
        internal fun read(headers: Headers, now: Instant): Conditions {
            fun date(name: String) = headers.all(name).singleOrNull()?.let { httpDate(it, now) }
            return Conditions(
                EntityTags.read(headers.all("If-Match")), date("If-Unmodified-Since"),
                EntityTags.read(headers.all("If-None-Match")), date("If-Modified-Since"),
                if ("Cache-Control" in headers) CacheControl.read(headers) else null,
            )
        }
    }
}

private fun List<String>.headerDocs() = flatMap { Header.string(it).optional().docs }
internal val conditionNames = ["If-Match", "If-Unmodified-Since", "If-None-Match", "If-Modified-Since"]

/** Declare the optional request fields of a conditional read. */
fun conditions(clock: Clock = Clock.System): Part<Conditions, InRequest> = PartOf(
    (conditionNames + "Cache-Control").headerDocs(),
    { Conditions.read(it.headers, clock.now()) },
    { value, out -> value.write(out.headers) },
)

sealed interface Conditional<out A> {
    data class Found<A>(val value: A, val metadata: CacheMetadata) : Conditional<A>
    data class NotModified(val metadata: CacheMetadata) : Conditional<Nothing>
    data object PreconditionFailed : Conditional<Nothing>
}

/** A conditional HEAD declares the same fields as GET and no response body. RFC 9110, 9.3.2. */
fun conditional(): Output<Conditional<Unit>> = conditional(constant(Unit))

/** The ordinary 200, a bodyless 304 with the same cache fields and a 412. RFC 9110, 15.4.5 and 15.5.13. */
@OptIn(GeneratedApi::class)
fun <A> conditional(body: Part<A, Anywhere>, clock: Clock = Clock.System): Output<Conditional<A>> {
    val metadata = PartOf<CacheMetadata, Anywhere>(metadataNames.headerDocs(), { incoming ->
        val headers = Headers.Builder()
        incoming.headers.forEach { name, value ->
            if (metadataNames.any { it.equals(name, true) }) headers.add(name, value)
        }
        CacheMetadata(headers.build(), clock.now())
    }, { value, out -> out.headers.addAll(value.headers) })
    val found = ok(PartOf<Conditional.Found<A>, Anywhere>(metadata.docs + body.docs, {
        Conditional.Found(body.read(it), metadata.read(it))
    }, { value, out ->
        metadata.write(value.metadata, out)
        body.write(value.value, out)
    }))
    val unchanged = case(Status.NotModified, metadata).transform({ Conditional.NotModified(it) }, { it.metadata })
    val failed = only(case(Status.PreconditionFailed), Conditional.PreconditionFailed)
    return oneOf([found, unchanged, failed]) {
        when (it) {
            is Conditional.Found -> 0
            is Conditional.NotModified -> 1
            Conditional.PreconditionFailed -> 2
        }
    }
}
