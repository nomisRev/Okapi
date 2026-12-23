package http

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.ByteStringBuilder
import kotlinx.io.bytestring.append
import kotlinx.io.bytestring.decodeToString
import kotlinx.io.bytestring.encodeToByteString

// Layer 0: HTTP is a function. Everything else in this library is built on the declarations of this file.

/**
 * The body of a message: none, bytes that are all here, or bytes that are still arriving.
 * An engine hands over [Bytes] when it has the whole body, so an ordinary message never meets a flow.
 * What the bytes are is said by the `Content-Type` header, as on the wire.
 */
sealed interface Content {
    data object Empty : Content

    data class Bytes(val bytes: ByteString) : Content {
        /** The text, when the bytes are text. */
        override fun toString(): String = bytes.decodeToString().takeIf { '\uFFFD' !in it } ?: "<${bytes.size} bytes>"
    }

    /**
     * Bytes as they arrive, cut where the network cut them. [length] is how many there will be, when that is known before.
     * The flow is collected once: it is the connection, and not a copy of what came over it.
     */
    class Stream(val length: Long?, val chunks: Flow<ByteString>) : Content {
        override fun toString(): String = if (length == null) "<stream>" else "<stream of $length bytes>"
    }
}

fun Content(text: String): Content = Content.Bytes(text.encodeToByteString())

fun Content(bytes: ByteString): Content = Content.Bytes(bytes)

fun Content(chunks: Flow<ByteString>, length: Long? = null): Content = Content.Stream(length, chunks)

/** The bytes of any content, as a flow: one chunk for bytes that are all here. */
fun Content.chunks(): Flow<ByteString> = when (this) {
    Content.Empty -> emptyFlow()
    is Content.Bytes -> flowOf(bytes)
    is Content.Stream -> chunks
}

/** All the bytes. A stream is read to its end, however long it is. */
suspend fun Content.toByteString(): ByteString = when (this) {
    Content.Empty -> ByteString()
    is Content.Bytes -> bytes
    is Content.Stream -> ByteStringBuilder().also { all -> chunks.collect { all.append(it) } }.toByteString()
}

suspend fun Content.decodeToString(): String = toByteString().decodeToString()

/**
 * For a body that is not read. A stream is a connection, and an engine has it back when the collection of the stream ends:
 * this begins the collection and ends it at once, without waiting for a byte. A stream that fails while it is left is left all the same.
 */
suspend fun Content.discard() {
    if (this !is Content.Stream) return
    coroutineScope {
        launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                chunks.firstOrNull()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }.cancelAndJoin()
    }
}

internal class TooLarge(val limit: Long) : Exception()

/** The content with all of its bytes here. A stream is read to its end, and not past [limit]. */
internal suspend fun Content.whole(limit: Long): Content = when (this) {
    Content.Empty -> this
    is Content.Bytes -> if (bytes.size > limit) throw TooLarge(limit) else this
    is Content.Stream -> {
        // A length that is said is believed, so that nothing is read of a body that is too large.
        if (length != null && length > limit) throw TooLarge(limit)
        val all = ByteStringBuilder()
        chunks.collect { chunk ->
            if (all.size + chunk.size.toLong() > limit) throw TooLarge(limit)
            all.append(chunk)
        }
        Content.Bytes(all.toByteString())
    }
}

/**
 * Where a request goes: the scheme, the host and the port of its URL. The [Request.path] and the [Request.query] are the rest of that URL.
 * `Origin("https://api.example.com")`, `Origin("http://localhost:8080")`.
 *
 * @param host without the brackets of an IPv6 address: `::1`.
 */
data class Origin(val scheme: Scheme, val host: String, val port: Port = scheme.defaultPort) {
    init {
        require(validHost(host)) { "`$host` is not the host of an origin." }
    }

    /** The request goes over TLS. */
    val secure: Boolean get() = scheme.secure

    /** The host, and the port when it is not the one of the scheme: `api.example.com`, `localhost:8080`, `[::1]:8080`. It is what `Host` says. */
    val authority: String
        get() = (if (':' in host) "[$host]" else host) + (if (port == scheme.defaultPort) "" else ":$port")

    override fun toString(): String = "$scheme://$authority"
}

// A name, or an address. An address of IPv6 is the one host with a colon: digits of sixteen, colons, and dots for the IPv4 at its end.
// A name is a reg-name of RFC 3986, 3.2.2: unreserved characters, sub-delims and escapes, kept as they were written. That is
// what `Host` may say (RFC 9110, 7.2), and what Go's server takes. A name of another alphabet is written as DNS has it,
// `xn--bcher-kva.example`, or in escapes. Two `Host` headers that a runtime joined, `a.example, b.example`, hold a space,
// which no host does.
private fun validHost(host: String): Boolean = when {
    host.isEmpty() -> false
    ':' in host -> host.all { it == ':' || it == '.' || it in '0'..'9' || it in 'a'..'f' }
    else -> regName(host)
}

/** RFC 3986, 3.2.2: `*( unreserved / pct-encoded / sub-delims )`, in small letters. */
private fun regName(host: String): Boolean {
    var index = 0
    while (index < host.length) {
        val char = host[index]
        index += when {
            char in 'a'..'z' || char in '0'..'9' || char in "-._~!$&'()*+,;=" -> 1
            char == '%' && index + 2 < host.length && host[index + 1].isHexDigit() && host[index + 2].isHexDigit() -> 3
            else -> return false
        }
    }
    return true
}

// A host is in small letters by then, its escapes too.
private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f'

/** The origin that [text] is: `https://api.example.com`, and nothing after it but a `/`. A port that is not said is the one of the scheme. */
fun Origin(text: String): Origin =
    originOrNull(text) ?: throw IllegalArgumentException("An origin is a scheme, a host and a port, like `https://api.example.com` or `http://localhost:8080`, and this is `$text`.")

/** As [Origin], and `null` for a text that is not an origin. */
fun originOrNull(text: String): Origin? {
    val mark = text.indexOf("://")
    if (mark < 0) return null
    val scheme = Scheme.of(text.substring(0, mark)) ?: return null
    return originOrNull(scheme, text.substring(mark + 3).removeSuffix("/"))
}

/**
 * For a server engine: the origin of a request that arrived over [scheme] and that said [authority] in `Host`, or in `:authority`.
 * `null` when that is not a host and a port.
 */
fun originOrNull(scheme: Scheme, authority: String): Origin? {
    val host: String
    val port: String?
    if (authority.startsWith('[')) {
        val end = authority.indexOf(']')
        if (end < 0) return null
        host = authority.substring(1, end)
        port = when {
            end == authority.length - 1 -> null
            authority[end + 1] == ':' -> authority.substring(end + 2)
            else -> return null
        }
        // What is in brackets is an address of IPv6.
        if (':' !in host) return null
    } else {
        val colon = authority.lastIndexOf(':')
        host = if (colon < 0) authority else authority.substring(0, colon)
        port = if (colon < 0) null else authority.substring(colon + 1)
        if (':' in host) return null
    }
    val number = when {
        // `a.example:` is a host and an empty port, which is the port of the scheme (RFC 3986, 3.2.3 and 6.2.3).
        port.isNullOrEmpty() -> scheme.defaultPort.number
        port.length > 5 || port.any { it !in '0'..'9' } -> return null
        else -> port.toInt()
    }
    val name = host.lowercase()
    return if (!Port.valid(number) || !validHost(name)) null else Origin(scheme, name, Port(number))
}

/**
 * A request. It is the same value on a client and on a server, and what [origin] is depends on who made it:
 *
 * - A server engine says where the request was sent: the scheme of the connection as the engine sees it,
 *   and the host and the port that the request named. Behind a proxy that is what the proxy sent: the engine does not read `Forwarded`.
 *   It is `null` only for a request of HTTP/1.0 that named no host.
 * - A client engine sends the request there. Without one the request goes to the origin that the engine was given,
 *   and an engine that was given none refuses it.
 * - A request that no engine carries has the origin that it was made with: none, for the request of a typed client.
 */
class Request(
    val method: Method,
    path: List<String>,
    val query: QueryParameters = QueryParameters.Empty,
    val headers: Headers = Headers.Empty,
    val body: Content = Content.Empty,
    val origin: Origin? = null,
) {
    /**
     * The segments of the path, unescaped: `/a/b%2Fc` is `["a", "b/c"]`, `/a/` is `["a", ""]` and `/` is `[]`.
     * `[""]` is made `[]`: both are the target `/`, and one target has one path, so a request arrives as it was sent.
     *
     * A segment is any text: `..` is one, and `%2F` puts a `/` in one. A handler that makes the name of a file of a segment checks it first.
     */
    val path: List<String> = if (path.size == 1 && path[0].isEmpty()) [] else path

    // Not a data class, which cannot change what its constructor is given. These are the members that one would have.

    fun copy(
        method: Method = this.method,
        path: List<String> = this.path,
        query: QueryParameters = this.query,
        headers: Headers = this.headers,
        body: Content = this.body,
        origin: Origin? = this.origin,
    ): Request = Request(method, path, query, headers, body, origin)

    override fun equals(other: Any?): Boolean =
        other is Request && method == other.method && path == other.path && query == other.query &&
            headers == other.headers && body == other.body && origin == other.origin

    override fun hashCode(): Int {
        var hash = method.hashCode()
        hash = 31 * hash + path.hashCode()
        hash = 31 * hash + query.hashCode()
        hash = 31 * hash + headers.hashCode()
        hash = 31 * hash + body.hashCode()
        return 31 * hash + origin.hashCode()
    }

    override fun toString(): String = "Request(method=$method, path=$path, query=$query, headers=$headers, body=$body, origin=$origin)"
}

/** A response. [status] is an `Int` at run time: see [Status]. */
data class Response(val status: Status, val headers: Headers = Headers.Empty, val body: Content = Content.Empty)

typealias HttpHandler = suspend (Request) -> Response
