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

/** The server has no room for this body now. It is nothing that the request did wrong, so it is no [Problem]. */
internal class NoRoom : Exception()

/** The content with all of its bytes here. A stream is read to its end, and not past [limit], nor past what [memory] has room for. */
internal suspend fun Content.whole(limit: Long, memory: BodyMemory? = null): Content = when (this) {
    Content.Empty -> this
    is Content.Bytes -> if (bytes.size > limit) throw TooLarge(limit) else this
    is Content.Stream -> {
        // A length that is said is believed, so that nothing is read of a body that is too large.
        if (length != null && length > limit) throw TooLarge(limit)
        val all = ByteStringBuilder()
        chunks.collect { chunk ->
            if (all.size + chunk.size.toLong() > limit) throw TooLarge(limit)
            if (memory != null && !memory.hold(chunk.size)) throw NoRoom()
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
        // One spelling for one host, so that two equal origins are equal values: `originOrNull` reads the others.
        require(canonicalHost(host) == host) {
            "`$host` is not the host of an origin as WHATWG URL writes it" + (canonicalHost(host)?.let { ", which is `$it`." }
                ?: if (notAscii(host)) ": write a name that is not ASCII as its A-label (`xn--…`, RFC 5890, 2.3.2.1), as a browser sends it." else ".")
        }
    }

    // A browser applies IDNA (UTS #46) before it sends `Origin`, so only a configured origin can be in Unicode: it is refused
    // with this hint, rather than converted with tables of Unicode on every platform. Raw, or escaped as UTF-8.
    private fun notAscii(host: String): Boolean =
        host.withIndex().any { [at, char] -> char.code > 0x7F || (char == '%' && at + 1 < host.length && host[at + 1] in "89abcdefABCDEF") }

    /** The request goes over TLS. */
    val secure: Boolean get() = scheme.secure

    /** The host, and the port when it is not the one of the scheme: `api.example.com`, `localhost:8080`, `[::1]:8080`. It is what `Host` says. */
    val authority: String
        get() = bracketed(host) + (if (port == scheme.defaultPort) "" else ":$port")

    override fun toString(): String = "$scheme://$authority"
}

/** [host] as an authority holds it: an IPv6 address in brackets (RFC 3986, 3.2.2), so that its colons are not the one of a port. */
internal fun bracketed(host: String): String = if (':' in host) "[$host]" else host

// A host is read as WHATWG URL reads the host of an http or https URL (URL Standard, 3.5), and kept as it writes one, so that
// two spellings of one host are one origin: a browser writes `Origin` that way. `[0:0:0:0:0:0:0:1]` is `[::1]` (RFC 5952, 4),
// `%61.example` is `a.example`, `A.EXAMPLE` is `a.example`.
//
// A name is a reg-name of RFC 3986, 3.2.2: unreserved characters and sub-delims, once its escapes are decoded. That is what
// `Host` may say (RFC 9110, 7.2). A name of another alphabet is read as DNS has it, `xn--bcher-kva.example`: an escape that
// decodes to a byte that is not ASCII is refused, where WHATWG would apply IDNA. Two `Host` headers that a runtime joined,
// `a.example, b.example`, hold a space, which no host does.

/** [host], without brackets, as WHATWG URL writes it, or `null` when it is no host. */
private fun canonicalHost(host: String): String? = when {
    host.isEmpty() -> null
    ':' in host -> ipv6(host)?.let(::ipv6Text)
    else -> name(host)
}

/** A reg-name with its escapes decoded, in small letters. */
private fun name(host: String): String? {
    val out = StringBuilder(host.length)
    var index = 0
    while (index < host.length) {
        var char = host[index]
        if (char == '%') {
            if (index + 2 >= host.length) return null
            val high = hexValue(host[index + 1])
            val low = hexValue(host[index + 2])
            if (high < 0 || low < 0) return null
            char = (high * 16 + low).toChar()
            index += 3
        } else {
            index++
        }
        if (char in 'A'..'Z') char += 'a' - 'A'
        // `%25` is a `%`, which WHATWG refuses in a host once it is decoded.
        if (!(char in 'a'..'z' || char in '0'..'9' || char in "-._~!$&'()*+,;=")) return null
        out.append(char)
    }
    return out.toString()
}

private fun hexValue(char: Char): Int = when (char) {
    in '0'..'9' -> char - '0'
    in 'a'..'f' -> char - 'a' + 10
    in 'A'..'F' -> char - 'A' + 10
    else -> -1
}

/** The eight pieces of an IPv6 address (RFC 4291, 2.2), read as the IPv6 parser of the URL Standard, 3.5, reads them. */
private fun ipv6(text: String): IntArray? {
    val address = IntArray(8)
    var piece = 0
    var compress = -1
    var at = 0
    if (text[0] == ':') {
        if (text.length < 2 || text[1] != ':') return null
        at = 2
        piece = 1
        compress = 1
    }
    while (at < text.length) {
        if (piece == 8) return null
        if (text[at] == ':') {
            if (compress >= 0) return null
            at++
            piece++
            compress = piece
            continue
        }
        var value = 0
        var length = 0
        while (length < 4 && at < text.length && hexValue(text[at]) >= 0) {
            value = value * 16 + hexValue(text[at])
            at++
            length++
        }
        if (at < text.length && text[at] == '.') {
            // An IPv4 address in the last two pieces: `::ffff:192.0.2.1`.
            if (length == 0 || piece > 6) return null
            at -= length
            var numbers = 0
            while (at < text.length) {
                if (numbers > 0) {
                    if (text[at] == '.' && numbers < 4) at++ else return null
                }
                if (at >= text.length || text[at] !in '0'..'9') return null
                var number = -1
                while (at < text.length && text[at] in '0'..'9') {
                    val digit = text[at] - '0'
                    number = when (number) {
                        -1 -> digit
                        0 -> return null
                        else -> number * 10 + digit
                    }
                    if (number > 255) return null
                    at++
                }
                address[piece] = address[piece] * 0x100 + number
                numbers++
                if (numbers == 2 || numbers == 4) piece++
            }
            if (numbers != 4) return null
            break
        }
        if (at < text.length) {
            if (text[at] != ':') return null
            at++
            if (at == text.length) return null
        }
        address[piece] = value
        piece++
    }
    if (compress >= 0) {
        var swaps = piece - compress
        piece = 7
        while (piece != 0 && swaps > 0) {
            val other = compress + swaps - 1
            address[piece] = address[other].also { address[other] = address[piece] }
            piece--
            swaps--
        }
    } else if (piece != 8) {
        return null
    }
    return address
}

/** RFC 5952, 4, as the URL Standard, 3.6, writes it: small letters, no leading zeros, `::` for the first longest run of two zeros or more. */
private fun ipv6Text(address: IntArray): String = buildString {
    var compress = -1
    var longest = 1
    var index = 0
    while (index < 8) {
        if (address[index] != 0) {
            index++
            continue
        }
        val start = index
        while (index < 8 && address[index] == 0) index++
        if (index - start > longest) {
            longest = index - start
            compress = start
        }
    }
    var skipping = false
    for (piece in 0 until 8) {
        if (skipping && address[piece] == 0) continue
        skipping = false
        if (piece == compress) {
            append(if (piece == 0) "::" else ":")
            skipping = true
            continue
        }
        append(address[piece].toString(16))
        if (piece != 7) append(':')
    }
}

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
        port.any { it !in '0'..'9' } -> return null
        // `*DIGIT` (RFC 3986, 3.2.3): `080` is 80, as WHATWG reads it.
        else -> port.trimStart('0').let { if (it.length > 5) return null else it.toIntOrNull() ?: 0 }
    }
    val name = canonicalHost(host) ?: return null
    return if (!Port.valid(number)) null else Origin(scheme, name, Port(number))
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
