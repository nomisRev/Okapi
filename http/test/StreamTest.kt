package http

import arrow.core.raise.either
import http.Method.GET
import http.Method.POST
import http.Method.PUT
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.ByteString
import kotlinx.io.bytestring.encodeToByteString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class StreamTest {
    @Serializable
    data class Token(val text: String, val index: Int)

    private val tokens = listOf(Token("héllo", 0), Token("wörld ✓", 1), Token("", 2), Token("a\nb", 3))

    private suspend fun Flow<ByteString>.joined(): ByteString = Content(this).toByteString()

    /** Every way to cut [bytes] in three chunks, the empty chunk included. */
    private fun cuts(bytes: ByteString): Sequence<Flow<ByteString>> = sequence {
        for (first in 0..bytes.size) for (second in first..bytes.size) {
            yield(flowOf(bytes.substring(0, first), bytes.substring(first, second), bytes.substring(second)))
        }
    }

    @Test
    fun `the elements of a stream do not depend on where the network cut it`() = runTest {
        val lines = json.lines<Token>()
        val wire = lines.sent(tokens.asFlow()).body.toByteString()
        assertEquals("{\"text\":\"héllo\",\"index\":0}\n{\"text\":\"wörld ✓\",\"index\":1}\n{\"text\":\"\",\"index\":2}\n{\"text\":\"a\\nb\",\"index\":3}\n", Content(wire).toString())
        for (chunks in cuts(wire)) assertEquals(tokens, lines.read(Incoming(emptyMap(), [], [], Content(chunks))).toList())
        // Lines that end with \r\n, an empty line, and a last line without an end.
        val crlf = "{\"text\":\"a\",\"index\":0}\r\n\r\n{\"text\":\"b\",\"index\":1}".encodeToByteString()
        for (chunks in cuts(crlf)) assertEquals(listOf(Token("a", 0), Token("b", 1)), lines.read(Incoming(emptyMap(), [], [], Content(chunks))).toList())

        val events = json.events<Token>()
        val sent = events.sent(tokens.asFlow()).body.toByteString()
        assertEquals("data: {\"text\":\"héllo\",\"index\":0}\n\n", Content(sent).toString().substringBefore("data: {\"text\":\"wörld"))
        for (chunks in cuts(sent)) assertEquals(tokens, events.read(Incoming(emptyMap(), [], [], Content(chunks))).toList())
    }

    @Test
    fun `an event is its data lines and a line is not longer than its limit`() = runTest {
        // A comment, a field that is not the data, data over two lines, data without a space, and an event that is never ended.
        val stream = ": hello\n\nevent: tick\nid: 7\ndata: one\n\ndata: two\ndata:lines\n\nretry: 5\n\ndata\n\ndata: lost"
        for (chunks in cuts(stream.encodeToByteString())) assertEquals(listOf("one", "two\nlines", ""), chunks.splitEvents().toList())
        // A line ends in `\r\n`, `\n` or a lone `\r`, wherever the network cut them.
        for (ends in listOf("\r\n", "\r")) {
            for (chunks in cuts(stream.replace("\n", ends).encodeToByteString())) assertEquals(listOf("one", "two\nlines", ""), chunks.splitEvents().toList(), ends)
        }
        for (chunks in cuts("data: 1\r\rdata: 2\r\n\ndata: 3\n\r".encodeToByteString())) assertEquals(listOf("1", "2", "3"), chunks.splitEvents().toList())
        // A line of NDJSON ends in `\n` alone.
        assertEquals(listOf("a\rb", "c"), flowOf("a\rb\r\nc".encodeToByteString()).splitLines().toList())
        // A value that the format prints over more than one line is still one event.
        val pretty = Format(MediaType.Application.Json, Json { prettyPrint = true })
        val written = pretty.events<Token>().sent(flowOf(Token("a", 1)))
        assertEquals(listOf(Token("a", 1)), pretty.events<Token>().read(written.arrives()).toList())
        // On a line it cannot be read back, so writing it is refused.
        assertFailsWith<IllegalStateException> { pretty.lines<Token>().sent(flowOf(Token("a", 1))).body.toByteString() }

        val long = flowOf("1234".encodeToByteString(), "5678".encodeToByteString(), "9\n".encodeToByteString())
        assertEquals(listOf("12345678"), flowOf("1234".encodeToByteString(), "5678\n".encodeToByteString()).splitLines(limit = 8).toList())
        assertEquals("a line is longer than 8 bytes", assertFailsWith<IllegalArgumentException> { long.splitLines(limit = 8).toList() }.message)
    }

    @Test
    fun `a stream is the same flow on the server and on the client`() = runTest {
        val complete = Endpoint(POST, "complete", ok(json.lines<Token>())) { json<String>() }
        val server = routes(complete.server { prompt -> prompt.split(' ').withIndex().map { [index, word] -> Token(word, index) }.asFlow() })

        val answer = server(complete.encode("a stream of tokens"))
        assertEquals(Headers.of("Content-Type" to "application/x-ndjson"), answer.headers)
        assertIs<Content.Stream>(answer.body)
        assertEquals("{\"text\":\"a\",\"index\":0}\n", answer.body.chunks().take(1).toList().single().let { Content(it).toString() })

        // The client of a stream takes the block that reads it.
        val call = complete.client(HttpClient(server))
        assertEquals(listOf(Token("a", 0), Token("stream", 1), Token("of", 2), Token("tokens", 3)), call("a stream of tokens") { it.toList() })
        assertEquals(Headers.of("Content-Type" to "application/json", "Accept" to "application/x-ndjson"), complete.encode("x").headers)

        // Server-sent events, as a browser reads them.
        val watch = Endpoint(GET, "watch", ok(json.events<Token>()))
        val watched = routes(watch.server { tokens.asFlow() })
        assertEquals(Headers.of("Content-Type" to "text/event-stream"), watched(watch.encode(Unit)).headers)
        val watching = watch.client(HttpClient(watched))
        assertEquals(tokens, watching { it.toList() })
        assertEquals("GET /watch\n  -> 200 body: text/event-stream", watch.describe())
    }

    @Test
    fun `a request can be a stream and is read while its handler runs`() = runTest {
        // Bytes as they are: an upload of any size, with the name from the path.
        val upload = Endpoint(PUT, "files" / Path.string("name"), ok(json<String>())) { name -> Parts.Pair(name, stream(MediaType.Image.Png)) }
        val files = routes(upload.server { [name, bytes] -> "$name: ${bytes.toList().sumOf { it.size }} bytes" })
        val megabyte = ByteString(ByteArray(1 shl 20))
        // It is not read whole, so it has no limit.
        assertEquals("cat.png: ${3 shl 20} bytes", upload.client(HttpClient(files))("cat.png" to flowOf(megabyte, megabyte, megabyte)))
        assertEquals(Status.UnsupportedMediaType, files(Request(PUT, listOf("files", "cat.png"), headers = ["Content-Type" to "text/plain"], body = Content("x"))).status)

        // Elements: the handler takes two, and no more of the request is read than they need.
        val first = Endpoint(POST, "first", ok(json<List<Int>>())) { json.lines<Int>() }
        val server = routes(first.server { numbers -> numbers.take(2).toList() })
        var read = 0
        val endless = flow {
            while (true) {
                read++
                emit(read)
            }
        }
        assertEquals(listOf(1, 2), first.client(HttpClient(server))(endless))
        assertEquals(2, read)
        // No body is the stream without an element.
        assertEquals(jsonResponse(Status.Ok, "[]"), server(Request(POST, listOf("first"))))
    }

    @Test
    fun `an element that cannot be read is a problem of the message it is in`() = runTest {
        val sum = Endpoint(POST, "sum", ok(json<Int>()), case(Status.UnprocessableContent, json<List<String>>())) { json.lines<Int>() }
        suspend fun answer(errors: Output<List<String>>): Response {
            val endpoint = Endpoint(POST, "sum", ok(json<Int>()), errors) { json.lines<Int>() }
            return routes(endpoint.server { numbers -> numbers.toList().sum() })(Request(POST, listOf("sum"), body = Content("1\n2\nthree\n")))
        }
        // In a request it is found while the handler runs, and it is answered as every request that cannot be read.
        assertEquals(Status.BadRequest, answer(sum.errors).status)
        val said = answer(sum.errors.malformed { problems -> problems.map { it.message.substringBefore(" at ") } })
        assertEquals(Status.UnprocessableContent, said.status)
        assertEquals(true, said.body.decodeToString().startsWith("[\"body: Unexpected JSON token"), said.body.decodeToString())
        // A handler that fails with something else is not a request that cannot be read.
        val failing = routes(sum.server { numbers -> numbers.map { require(it < 2) { "too much" } }.toList().size })
        assertEquals("too much", assertFailsWith<IllegalArgumentException> { failing(Request(POST, listOf("sum"), body = Content("1\n2\n"))) }.message)

        // In a response the client has the elements before it, and then the stream fails.
        val numbers = Endpoint(GET, "numbers", ok(json.lines<Int>()))
        val call = numbers.client(HttpClient { Response(Status.Ok, ["Content-Type" to "application/x-ndjson"], Content("1\n2\nthree\n")) })
        val seen = ArrayList<Int>()
        assertFailsWith<Rejected> { call { numbers -> numbers.collect { seen += it } } }
        assertEquals(listOf(1, 2), seen)
    }

    @Test
    fun `an error is raised before the stream is read`() = runTest {
        val numbers = Endpoint(GET, "numbers" / Path.int("upTo"), ok(json.lines<Int>()), case(Status.UnprocessableContent, json<String>()))
        val server = routes(numbers.server { upTo ->
            if (upTo < 0) raise("negative")
            flow {
                for (number in 1..upTo) emit(number)
                // The handler has returned, and the status is on its way: there is nothing left to raise into.
                if (upTo > 2) raise("too many")
            }
        })
        val call = numbers.client(HttpClient(server))
        assertEquals(listOf(1, 2), either { call(2) { it.toList() } }.getOrNull())
        assertEquals("negative", either { call(-1) { it.toList() } }.leftOrNull())
        // Raised inside the flow, it is a failure of the stream: the elements before it have arrived.
        val seen = ArrayList<Int>()
        val late = assertFailsWith<IllegalStateException> { either { call(3) { numbers -> numbers.collect { seen += it } } } }
        assertEquals(listOf(1, 2, 3), seen.toList())
        assertEquals("RaiseLeakedException", late::class.simpleName)
    }
}
