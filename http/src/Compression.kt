package http

import kotlinx.coroutines.flow.Flow
import kotlinx.io.bytestring.ByteString

/** A content coding (RFC 9110, 8.4). Each collection must start a fresh encoder. */
class ContentCoding(val name: String, val encode: (Flow<ByteString>) -> Flow<ByteString>) {
    init {
        require(name.isNotEmpty() && name.all { it.isTokenChar() } && name != "*" && !name.equals("identity", true))
    }
}

/**
 * Negotiate response compression. Equal weights prefer the first offered coding.
 * By default compress text, JSON, XML, JavaScript and SVG, leaving event streams alone.
 * Mount on public responses. Mixing secrets with attacker-controlled text can disclose them via size.
 */
fun compression(
    first: ContentCoding,
    vararg others: ContentCoding,
    eligible: (Response) -> Boolean = ::compressible,
): Middleware {
    val offered = listOf(first, *others)
    return { next ->
        { request ->
            val response = next(request)
            val headers = response.headers
            when {
                response.body === Content.Empty || response.status.bodiless || response.status == Status.ResetContent ||
                    response.status == Status.PartialContent || "Content-Range" in headers || "Content-Encoding" in headers ||
                    headers.all("Cache-Control").any { members(it).any { d -> d.equals("no-transform", true) } } ||
                    !eligible(response) -> response
                else -> response.encoded(request.headers.all("Accept-Encoding"), offered)
            }
        }
    }
}

private fun compressible(response: Response): Boolean {
    val type = response.headers["Content-Type"]?.let { MediaType.parseOrNull(it) } ?: return false
    return when (type.type) {
        "text" -> type.subtype != "event-stream"
        "application" -> type.subtype == "json" || type.subtype == "xml" || type.subtype == "javascript" ||
            type.subtype.endsWith("+json") || type.subtype.endsWith("+xml")
        "image" -> type.subtype == "svg+xml"
        else -> false
    }
}

// RFC 9110, 12.5.3 and 12.5.5. Offer identity if the field is absent or empty.
// A specific entry overrides a wildcard, including an explicit refusal.
private fun Response.encoded(fields: List<String>, offered: List<ContentCoding>): Response {
    val varied = if (headers.all("Vary").any { members(it).any { name -> name == "*" || name.equals("Accept-Encoding", true) } })
        headers else headers + ("Vary" to "Accept-Encoding")
    val coding = acceptedCoding(fields, offered.map { it.name }) { true }
        ?: return Response(Status.NotAcceptable, Headers.Builder().apply { for (field in varied.all("Vary")) add("Vary", field) }.build())
    if (coding == "identity") return copy(headers = varied)
    val best = offered.first { it.name == coding }

    // RFC 9110, 8.8.3.3. A strong validator of the original bytes cannot identify the coded representation.
    var coded = varied.without("Content-Length").without("Accept-Ranges").without("Content-Digest").without("Repr-Digest").without("Content-MD5")
    if (coded["ETag"]?.startsWith("W/") == false) coded = coded.without("ETag")
    return copy(headers = coded + ("Content-Encoding" to best.name), body = Content(best.encode(body.chunks())))
}

// RFC 9110, 12.5.3. Probe only acceptable representations in descending order of preference.
internal inline fun acceptedCoding(fields: List<String>, offered: List<String>, available: (String) -> Boolean): String? {
    if (fields.isEmpty()) return "identity"
    val weights = buildMap {
        for (field in fields) for (item in members(field)) {
            val name = item.substringBefore(';').trim().lowercase()
            val parameter = item.substringAfter(';', "").trim()
            val q = when {
                ';' !in item -> 1.0
                parameter.startsWith("q=", true) -> weight(parameter.drop(2)) ?: continue
                else -> continue
            }
            put(if (name == "x-gzip") "gzip" else name, q)
        }
    }
    val wildcard = weights["*"] ?: 0.0
    val identity = weights["identity"]
    val candidates = offered.map { it to (weights[it.lowercase()] ?: wildcard) }
        .filter { it.second > 0.0 && it.second >= (identity ?: 0.0) }
        .sortedByDescending { it.second }
    for ([name, _] in candidates) if (available(name)) return name
    return if ((identity ?: weights["*"]) == 0.0) null else "identity"
}
