package http

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext

// An engine puts an [HttpHandler] on a network: it serves one, or it is one that sends.
// This file is what the engines share, so that a handler does not see which engine runs it.
//
// What every engine does, and what `http-engine-tests` checks of each. `docs/engines.md` is the long form:
// the lifecycle of an exchange, what cancels it, where its failures go, and what each runtime cannot give.
// - An exchange is one coroutine: it calls the handler, and then it collects the stream of the response.
//   A client that goes away cancels it, and so does a server that stops.
// - A streamed body is the connection. On a client it is given back when the collection ends, in any way.
//   An engine has no timer for a stream that nobody collects: an [HttpClient] ends every stream with the call that opened it.
// - A request says where it goes: [Request.origin]. A server engine fills it in, and a client engine sends the request there.
//   What the request does not say and the engine sees, the peer of the connection, is [connection].
// - The headers of the framing are the engine's: see [framing].

/** A server that listens. [port] is the one it got when it asked for any: `port = null`. */
class Server(val port: Port)

/**
 * What a server that speaks TLS says it is: its [chain] of certificates, its own first, and its [privateKey]. Both are PEM,
 * as `openssl` writes them and as Netty, Node and Deno take them: text, so that it comes from a file, a secret store or a test.
 * The key is PKCS #8: `-----BEGIN PRIVATE KEY-----`. `openssl pkcs8 -topk8 -nocrypt` makes one of another key.
 */
class Certificate(val chain: String, val privateKey: String) {
    init {
        require("-----BEGIN CERTIFICATE-----" in chain) { "A chain is PEM: -----BEGIN CERTIFICATE-----." }
        require("-----BEGIN PRIVATE KEY-----" in privateKey) { "A private key is PEM in PKCS #8: -----BEGIN PRIVATE KEY-----. `openssl pkcs8 -topk8 -nocrypt` makes one." }
    }

    // The key is a secret: it is not in a log.
    override fun toString(): String = "Certificate(chain=${chain.length} characters, privateKey=***)"
}

/**
 * Who is at the other end of the connection that a request came over: the address and the port of the peer.
 * It is not in the [Request], because the request does not say it: the engine sees it.
 *
 * The peer is whoever opened the connection. Behind a proxy or a load balancer that is the proxy, and the client is
 * in a header that the proxy adds: `Forwarded`, `X-Forwarded-For`.
 *
 * @param address an IP address as text: `203.0.113.7`, `::1`.
 */
class Connection(val address: String, val port: Port) : AbstractCoroutineContextElement(Connection) {
    companion object Key : CoroutineContext.Key<Connection>

    override fun toString(): String = "Connection(${bracketed(address)}:$port)"
}

/**
 * The memory that a server has for the bodies of its requests. An engine with a limit puts one in the context of an exchange, and a body that an
 * endpoint reads whole is counted in it. The engine gives back what was held when the exchange ends.
 */
abstract class BodyMemory : AbstractCoroutineContextElement(BodyMemory) {
    companion object Key : CoroutineContext.Key<BodyMemory>

    /** Holds [bytes] more. `false` when there is no room: then nothing was added, and the request is answered with 503 (RFC 9110, 15.6.4). */
    abstract fun hold(bytes: Int): Boolean
}

/**
 * The connection of the request that this coroutine answers. It is `null` when nobody knows it:
 *
 * - No engine runs the handler: it is called in memory, in a test or by another handler.
 * - The engine is a function that a platform calls for each request, and the platform does not say who is calling.
 *   Cloudflare Workers is one: there the address of the client is the header `CF-Connecting-IP`.
 *   `Deno.serve` and the server of Node do say it.
 *
 * Whether a request came over TLS is in the request: [Origin.secure].
 */
suspend fun connection(): Connection? = currentCoroutineContext()[Connection]

private val FRAMING: List<String> = ["Content-Length", "Transfer-Encoding", "Connection", "Keep-Alive", "Host"]

/**
 * The headers that say how a message lies on its connection, and for which host it is.
 * An engine writes them from the body and from its origin, and does not send what a message says for them.
 * `fetch` refuses them in a request for the same reason.
 */
fun framing(name: String): Boolean = FRAMING.any { Headers.sameName(it, name) }

private const val HEX = "0123456789ABCDEF"

/**
 * A letter, a digit and `-._~` are written as they are, and every other byte of the UTF-8 as `%XX` (RFC 3986, 2.1 and 2.5).
 * A lone surrogate, which UTF-8 cannot carry, is written as U+FFFD, as WHATWG URL does (it reads a scalar value string):
 * the JVM would write `?` and the other platforms U+FFFD.
 */
internal fun StringBuilder.escaped(text: String): StringBuilder {
    for (byte in scalars(text).encodeToByteArray()) {
        val code = byte.toInt() and 0xFF
        val char = code.toChar()
        if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char == '-' || char == '.' || char == '_' || char == '~') append(char)
        else append('%').append(HEX[code shr 4]).append(HEX[code and 0xF])
    }
    return this
}

/** [text] with each lone surrogate as U+FFFD. */
private fun scalars(text: String): String {
    var index = 0
    while (index < text.length) {
        val char = text[index]
        if (char.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) index += 2
        else if (char.isSurrogate()) break
        else index++
    }
    if (index == text.length) return text
    return buildString(text.length) {
        var at = 0
        while (at < text.length) {
            val char = text[at]
            if (char.isHighSurrogate() && at + 1 < text.length && text[at + 1].isLowSurrogate()) {
                append(char).append(text[at + 1])
                at += 2
            } else {
                append(if (char.isSurrogate()) '\uFFFD' else char)
                at++
            }
        }
    }
}

private fun hex(char: Char): Int = when (char) {
    in '0'..'9' -> char - '0'
    in 'a'..'f' -> char - 'a' + 10
    in 'A'..'F' -> char - 'A' + 10
    else -> -1
}

/** `null` for an escape that is not one, and for bytes that are not UTF-8. */
private fun unescaped(text: String, plusIsSpace: Boolean): String? {
    // A lone surrogate, which no UTF-8 is, reads as U+FFFD, as it is written.
    if ('%' !in text && !(plusIsSpace && '+' in text)) return scalars(text)
    // An escape is three characters for one byte, and a character is three bytes at most.
    val bytes = ByteArray(text.length * 3)
    var size = 0
    var index = 0
    while (index < text.length) {
        val char = text[index]
        when {
            char == '%' -> {
                if (index + 2 >= text.length) return null
                val high = hex(text[index + 1])
                val low = hex(text[index + 2])
                if (high < 0 || low < 0) return null
                bytes[size++] = (high * 16 + low).toByte()
                index += 3
            }
            char == '+' && plusIsSpace -> {
                bytes[size++] = ' '.code.toByte()
                index++
            }
            char.code < 0x80 -> {
                bytes[size++] = char.code.toByte()
                index++
            }
            else -> {
                // What is not ASCII is not an escape either: it stands for its own UTF-8.
                val end = if (char.isHighSurrogate() && index + 1 < text.length) index + 2 else index + 1
                val encoded = scalars(text.substring(index, end)).encodeToByteArray()
                encoded.copyInto(bytes, size)
                size += encoded.size
                index = end
            }
        }
    }
    return try {
        bytes.decodeToString(0, size, throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        null
    }
}

/** The path and the query as one line, which is what a client engine sends: `/users/7?tag=a&tag=b`. */
fun Request.target(): String = buildString {
    if (path.isEmpty()) append('/')
    for (segment in path) append('/').escaped(segment)
    var first = true
    query.forEach { name, value ->
        append(if (first) '?' else '&').escaped(name).append('=').escaped(value)
        first = false
    }
}

/**
 * The request that a server engine received: [target] is the line that [Request.target] writes, and [origin] is where it was sent,
 * which [originOrNull] reads from the scheme of the connection and from `Host`.
 * In the absolute form, `http://host/users/7`, the origin is the one of the target and not of `Host` (RFC 9112, 3.2.2).
 * `null` when it cannot be read: it is neither a path nor the absolute form of `http` or `https`, an escape is not one, the bytes are not UTF-8,
 * or it holds `#` or `\`.
 * A segment `.` or `..` is one like any other: an engine whose runtime reads the target as a URL never gives one (docs/engines.md, 8.1).
 * A segment is unescaped after the path is cut, so an escaped `/` stays inside its segment. In a query `+` is a space.
 */
fun requestOrNull(method: Method, target: String, headers: Headers = Headers.Empty, body: Content = Content.Empty, origin: Origin? = null): Request? {
    if (!target.startsWith('/')) {
        // The absolute form, `http://host/x`: a server must accept it, and it is the URL of the request, its scheme and its
        // host over those of the connection and of `Host` (RFC 9112, 3.2.2 and 3.3).
        val mark = target.indexOf("://")
        if (mark < 0) return null
        val scheme = Scheme.of(target.substring(0, mark)) ?: return null
        val start = mark + 3
        val end = target.indexOfAny(['/', '?'], start).let { if (it < 0) target.length else it }
        val named = originOrNull(scheme, target.substring(start, end)) ?: return null
        val rest = target.substring(end)
        return requestOrNull(method, if (rest.startsWith('/')) rest else "/$rest", headers, body, named)
    }
    // A target is `absolute-path [ "?" query ]` (RFC 9112, 3.2.1): no fragment, which a client separates before it sends (RFC 3986, 3.5),
    // and no `\`, which is no `pchar` (RFC 3986, 3.3). "Recipients of an invalid request-line SHOULD respond with ... 400" (RFC 9112, 3.2). Readers
    // disagree on both: OkHttp, Netty's QueryStringDecoder and WHATWG URL cut at `#` and make `\` a `/`, Go and Node keep them.
    // A proxy that reads `/public#/../admin` or `/a\..\admin` as one of them is told another path than the handler (issue 41, layer 3).
    if ('#' in target || '\\' in target) return null
    val mark = target.indexOf('?')
    val rawPath = if (mark < 0) target else target.substring(0, mark)
    val path: List<String> = if (rawPath == "/") [] else rawPath.substring(1).split('/').map { unescaped(it, plusIsSpace = false) ?: return null }
    val query = QueryParameters.Builder()
    if (mark >= 0) for (pair in target.substring(mark + 1).split('&')) {
        if (pair.isEmpty()) continue
        val equals = pair.indexOf('=')
        val name = unescaped(if (equals < 0) pair else pair.substring(0, equals), plusIsSpace = true) ?: return null
        val value = if (equals < 0) "" else unescaped(pair.substring(equals + 1), plusIsSpace = true) ?: return null
        query.add(name, value)
    }
    return Request(method, path, query.build(), headers, body, origin)
}
