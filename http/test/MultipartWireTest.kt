package http

import kotlinx.io.bytestring.*
import kotlin.test.*

class MultipartWireTest {
    private val defaults = MultipartLimits()
    private val first = "--Ab\r\nContent-Disposition: form-data; name=q\r\n\r\n"
    private val last = "\r\n--Ab--"

    private fun MultipartDecoder.feed(chunk: ByteString): List<Frame> = buildList { feed(chunk) { add(it) } }

    private fun read(vararg chunks: ByteString): List<Frame> = buildList {
        val decoder = MultipartDecoder("Ab", defaults)
        chunks.forEach { addAll(decoder.feed(it)) }
        addAll(decoder.finish())
    }

    private fun refuse(status: Status = Status.BadRequest, body: () -> Unit) {
        val problem = assertFailsWith<Rejected>(block = body).problems.single()
        assertEquals(In.Body, problem.location)
        assertEquals(status, problem.status)
    }

    @Test
    fun `a quoted boundary is case sensitive and obeys the MIME grammar`() {
        fun parse(boundary: String) = multipartBoundary(MediaType("Multipart/Form-Data; BOUNDARY=\"$boundary\""))
        val chars = "A0 '()+_,-./:=?z"
        assertEquals(chars, parse(chars))
        assertEquals("a".repeat(70), parse("a".repeat(70)))
        for (invalid in listOf("", " ", "trailing ", "A@", "ä", "x".repeat(71))) refuse { parse(invalid) }
        refuse { multipartBoundary(MediaType.Multipart.FormData) }
        refuse(Status.UnsupportedMediaType) { multipartBoundary(null) }
        refuse(Status.UnsupportedMediaType) { multipartBoundary(MediaType.Multipart.Mixed) }
        assertNotEquals(newBoundary(), newBoundary())
    }

    @Test
    fun `each cut of the same stream preserves headers and binary data`() {
        val header = "discard --Ab\r\n--Ab \t\r\n" +
            "cOnTeNt-DisPoSiTiOn: FORM-DATA; ignored=\";name=other\";\r\n" +
            "\tNaMe = \"文;\\\"\"; FileName=\"ä%22%0D%0A%20\\\\x\"\r\n" +
            "X-Ignore: unknown\r\nContent-Type: TEXT/PLAIN; charset=UTF-8\r\n\r\n"
        val body = ByteStringBuilder().apply {
            append(ByteArray(256) { it.toByte() })
            append("\r\n--ab\r\n--A\r\n--AbX\r\n--Ab-\r\n--Ab--more\r\n--Ab \tZ\r\n--Ab\r\r\n".encodeToByteString())
        }.toByteString()
        val wire = ByteStringBuilder().apply {
            append(header.encodeToByteString())
            append(body)
            append("\r\n$first$last\t \r\n--Ab\r\nepilogue".encodeToByteString())
        }.toByteString()
        fun check(frames: List<Frame>) {
            val start = assertIs<Start>(frames.first())
            assertEquals("文;\"", start.name)
            assertEquals("ä\"\r\n%20\\x", start.filename)
            assertEquals(MediaType("text/plain;charset=utf-8"), start.type)
            val actual = ByteStringBuilder()
            frames.drop(1).dropLast(3).forEach { actual.append(assertIs<Data>(it).bytes) }
            assertEquals(body, actual.toByteString())
            assertSame(End, frames[frames.size - 3])
            val second = assertIs<Start>(frames[frames.size - 2])
            assertEquals("q", second.name)
            assertNull(second.filename)
            assertNull(second.type)
            assertSame(End, frames.last())
        }
        for (i in 0..wire.size) check(read(wire.substring(0, i), wire.substring(i)))
        check(read(*Array(wire.size) { wire.substring(it, it + 1) }))
    }

    @Test
    fun `a closing delimiter can end at EOF and can be the whole form`() {
        assertTrue(read(multipartClose("Ab")).isEmpty())
        assertTrue(read("--Ab--".encodeToByteString()).isEmpty())
        assertSame(End, read((first + last + " \t").encodeToByteString()).last())
        val decoder = MultipartDecoder("Ab", defaults)
        assertIs<Start>(decoder.feed(first.encodeToByteString()).single())
        val block = ByteString(ByteArray(64 * 1024) { 12 })
        repeat(64) { assertSame(block, assertIs<Data>(decoder.feed(block).single()).bytes) }
        assertTrue(decoder.feed(last.encodeToByteString()).isEmpty())
        assertSame(End, decoder.finish().single())
    }

    @Test
    fun `names cannot inject headers and the client quotes Unicode metadata`() {
        val name = "a\";\r\nX: y"
        val filename = "文\\file\n"
        val header = defaults.header("Ab", name, filename, MediaType.Application.OctetStream)
        assertEquals("--Ab\r\nContent-Disposition: form-data; name=\"a%22;%0D%0AX: y\"; filename=\"文\\\\file%0A\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n", header.decodeToString())
        val start = assertIs<Start>(read(header, last.encodeToByteString()).first())
        assertEquals(name, start.name)
        assertEquals(filename, start.filename)
        val empty = read(defaults.header("Ab", "", "", null), last.encodeToByteString())
        assertEquals("", assertIs<Start>(empty.first()).filename)
        refuse { defaults.header("Ab", "a\u0000b", null, null) }
    }

    @Test
    fun `malformed fields and truncated bodies fail with a body problem`() {
        val disposition = "Content-Disposition: form-data; name=q"
        for (fields in listOf(
            "X: y", "Content-Disposition: attachment; name=q", "Content-Disposition: form-data",
            "Content-Disposition: form-data; name=\"oops", "$disposition; NaMe=x", "$disposition\r\n$disposition",
            "$disposition\r\nContent-Type: broken", "$disposition\r\nContent-Type: a/b\r\nContent-Type: a/c",
            "$disposition\nX: y", "$disposition\r\nBad Header: y",
        )) refuse { read("--Ab\r\n$fields\r\n\r\ndata$last".encodeToByteString()) }
        refuse { read("--Ab\r\n$disposition; filename=\"".encodeToByteString(), ByteString(-1), "\"\r\n\r\n$last".encodeToByteString()) }
        val complete = first + "data" + last
        for (i in complete.indices) refuse { read(complete.take(i).encodeToByteString()) }
        for (suffix in listOf("\r", "x", "\n")) refuse { read((complete + suffix).encodeToByteString()) }
    }

    @Test
    fun `a later malformed header cannot hide an earlier section in the same chunk`() {
        val wire = (first + "first\r\n--Ab\r\nBad header\r\n\r\n").encodeToByteString()
        val frames = mutableListOf<Frame>()
        refuse { MultipartDecoder("Ab", defaults).feed(wire) { frames.add(it) } }
        assertEquals("q", assertIs<Start>(frames[0]).name)
        assertEquals("first", assertIs<Data>(frames[1]).bytes.decodeToString())
        assertSame(End, frames[2])
    }

    @Test
    fun `headers and padding and section count have inclusive limits`() {
        val fill = "x".repeat(16 * 1024 - (first.length - "--Ab\r\n".length))
        read((first.replace("name=q", "name=$fill" + "q") + last).encodeToByteString())
        refuse(Status.ContentTooLarge) { read(("--Ab\r\n" + "x".repeat(16 * 1024 + 1)).encodeToByteString()) }
        refuse(Status.ContentTooLarge) { defaults.header("Ab", "文".repeat(8192), null, null) }
        val padded = "--Ab--" + " ".repeat(1024)
        read(padded.encodeToByteString())
        refuse(Status.ContentTooLarge) { read("$padded ".encodeToByteString()) }
        val many = (first + "\r\n").repeat(1024)
        read((many + "--Ab--").encodeToByteString())
        refuse(Status.ContentTooLarge) { read((many + first + last).encodeToByteString()) }
    }
}
