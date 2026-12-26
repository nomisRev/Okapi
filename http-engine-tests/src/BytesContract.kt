package http.engine

import http.Content
import http.HttpHandler
import http.Request
import http.Response
import http.Status
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Layer 4 of issue 41: bytes that no client of ours sends, written to the socket of a server engine, and what the handler is
 * given of them. Every engine gives the same [expected] answer, or one of its [differences], which docs/engines.md lists.
 *
 * A text here is bytes: each character is one byte, `\u00e9` the byte E9. An answer is the request as the handler saw it,
 * `[segments] ?query origin`, or `refused <status>` when no handler was called.
 */
abstract class BytesContract {
    /** Serves [handler] on 127.0.0.1, and gives [block] its port. */
    abstract suspend fun <A> listening(handler: HttpHandler, block: suspend (port: Int) -> A): A

    /** Writes [bytes] to [port], and reads until the server closes the connection. One character is one byte both ways. */
    abstract suspend fun exchange(port: Int, bytes: String): String

    /** The cases where this engine answers otherwise, by case, with what it answers: each is in docs/engines.md with its reason. */
    open val differences: Map<String, String> = emptyMap()

    @Test
    fun `every engine reads the same bytes the same way`() = live {
        var seen: String? = null
        val seeing: HttpHandler = { request ->
            seen = observed(request)
            Response(Status.Ok, body = Content("seen"))
        }
        val answers = listening(seeing) { port ->
            cases.map { [name, request] ->
                seen = null
                val answer = exchange(port, request)
                name to (seen ?: "refused " + answer.substringAfter("HTTP/1.1 ").take(3))
            }
        }
        val wrong = answers.filter { [name, answer] -> answer != (differences[name] ?: expected.getValue(name)) }
        assertEquals("", wrong.joinToString("\n") { [name, answer] -> "$name: $answer, not ${differences[name] ?: expected.getValue(name)}" })
        // A difference that no engine shows any more is taken out.
        assertEquals([], differences.keys - cases.keys)
    }

    companion object {
        /** A host that creates a fresh instance per request returns this observation to its test driver. */
        fun observed(request: Request): String {
            val query = (0 until request.query.size).joinToString("&") { request.query.name(it) + "=" + request.query.value(it) }
            return "${request.path} ?$query ${request.origin}"
        }

        private fun get(target: String, host: String = "x.example") = "GET $target HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"

        /** By name, the bytes of one request. */
        val cases: Map<String, String> = linkedMapOf(
            "a path" to get("/a/b?c=d"),
            "escapes" to get("/a%2Fb/caf%C3%A9?q=%26%20"),
            "raw UTF-8 in the path" to get("/caf\u00c3\u00a9"),
            "raw Latin-1 in the path" to get("/caf\u00e9"),
            "raw UTF-8 in the query" to get("/a?q=caf\u00c3\u00a9"),
            "a fragment" to get("/a#b"),
            "a NUL" to get("/a\u0000b"),
            "a control character" to get("/a\u0001b"),
            "a DEL" to get("/a\u007fb"),
            "a tab" to get("/a\tb"),
            "a dot segment" to get("/a/./b"),
            "a dot-dot segment" to get("/a/../b"),
            "an escaped dot-dot segment" to get("/a/%2e%2E/b"),
            "a backslash" to get("/a\\b"),
            "two slashes first" to get("//evil.example/a"),
            "a bad escape" to get("/a%zz"),
            "a bad escape in the query" to get("/a?q=%zz"),
            "an escaped NUL" to get("/a%00b"),
            "a quote and braces" to get("/a\"{}|^`"),
            "a host in capitals" to get("/", "X.EXAMPLE"),
            "a host with its default port" to get("/", "x.example:80"),
            "a host with a port of leading zeros" to get("/", "x.example:0080"),
            "an IPv6 host as it can be written" to get("/", "[0:0::1]"),
            "an IDN host as UTF-8" to get("/", "caf\u00c3\u00a9.example"),
            "an IDN host as its A-label" to get("/", "xn--caf-dma.example"),
            "an escaped host" to get("/", "%78.example"),
            "a host with userinfo" to get("/", "u@x.example"),
            "no host" to "GET / HTTP/1.1\r\nConnection: close\r\n\r\n",
            "two hosts" to "GET / HTTP/1.1\r\nHost: a.example\r\nHost: b.example\r\nConnection: close\r\n\r\n",
        )

        /**
         * What a server answers. A target that is not ASCII is read as UTF-8 (RFC 3987, 3.1), as Go and Deno read it. A fragment and `\`
         * are refused (RFC 9112, 3.2): readers disagree on what they mean (`requestOrNull`). `"{}|^`` ` `` reach the handler, as on Go,
         * Netty and Node, though RFC 3986, 3.3, leaves them out of a path: no reader reads them as anything else, and a browser sends
         * `|` as it is. `Host` is read by RFC 9110, 7.2, and RFC 9112, 3.2.
         */
        val expected: Map<String, String> = mapOf(
            "a path" to "[a, b] ?c=d http://x.example",
            "escapes" to "[a/b, café] ?q=&  http://x.example",
            "raw UTF-8 in the path" to "[café] ? http://x.example",
            "raw Latin-1 in the path" to "refused 400",
            "raw UTF-8 in the query" to "[a] ?q=café http://x.example",
            "a fragment" to "refused 400",
            "a NUL" to "refused 400",
            "a control character" to "refused 400",
            "a DEL" to "refused 400",
            "a tab" to "refused 400",
            "a dot segment" to "[a, ., b] ? http://x.example",
            "a dot-dot segment" to "[a, .., b] ? http://x.example",
            "an escaped dot-dot segment" to "[a, .., b] ? http://x.example",
            "a backslash" to "refused 400",
            "two slashes first" to "[, evil.example, a] ? http://x.example",
            "a bad escape" to "refused 400",
            "a bad escape in the query" to "refused 400",
            "an escaped NUL" to "[a\u0000b] ? http://x.example",
            "a quote and braces" to "[a\"{}|^`] ? http://x.example",
            "a host in capitals" to "[] ? http://x.example",
            "a host with its default port" to "[] ? http://x.example",
            "a host with a port of leading zeros" to "[] ? http://x.example",
            "an IPv6 host as it can be written" to "[] ? http://[::1]",
            "an IDN host as UTF-8" to "refused 400",
            "an IDN host as its A-label" to "[] ? http://xn--caf-dma.example",
            "an escaped host" to "[] ? http://x.example",
            "a host with userinfo" to "refused 400",
            "no host" to "refused 400",
            "two hosts" to "refused 400",
        )
    }
}
