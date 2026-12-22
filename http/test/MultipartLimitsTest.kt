package http

import http.Method.POST
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.*

class MultipartLimitsTest {
    private val one = MultipartLimits(maxParts = 1)
    private val fields = Field.string("q").list()
    private val section = Section("q", null, null, flowOf("text".encodeToByteString()))

    private inline fun tooLarge(block: () -> Unit) {
        val problem = assertFailsWith<Rejected>(block = block).problems.single()
        assertEquals(In.Body, problem.location)
        assertEquals(Status.ContentTooLarge, problem.status)
    }

    @Test
    fun `invalid framing limits fail at configuration time`() {
        assertFailsWith<IllegalArgumentException> { MultipartLimits(maxParts = 0) }
        assertFailsWith<IllegalArgumentException> { MultipartLimits(maxHeaderBytes = 0) }
        assertFailsWith<IllegalArgumentException> { MultipartLimits(maxPaddingBytes = -1) }
    }

    @Test
    fun `bounded readers and writers use their own count even after setting a body limit`() {
        val strict = multipart(fields, limits = one).limit(4096)
        val relaxed = multipart(fields, limits = one.copy(maxParts = 2))
        val values = listOf("a", "a")
        val incoming = relaxed.sent(values).arrives()
        tooLarge { strict.sent(values) }
        tooLarge { strict.read(incoming) }
        assertEquals(values, relaxed.read(incoming))
        assertEquals(listOf("a"), strict.read(strict.sent(listOf("a")).arrives()))
    }

    @Test
    fun `a part count can be raised or disabled without affecting other requests`() {
        val values = List(1025) { "a" }
        val larger = multipart(fields, MultipartLimits(maxParts = values.size))
        val incoming = larger.sent(values).arrives()
        tooLarge { multipart(fields).read(incoming) }
        val unlimited = multipart(fields, MultipartLimits(maxParts = null))
        assertEquals(values, unlimited.read(incoming))
        assertEquals(values, larger.read(unlimited.sent(values).arrives()))
    }

    @OptIn(GeneratedApi::class)
    @Test
    fun `typed streaming counts unknown parts and checks both client producers`() = runTest {
        val q = Section.string("q").occurs()
        val cases = SectionCases<String>(listOf(q.readAs { it }), q::write)
        val body = multipartStream(cases, limits = one).limit(4096)
        tooLarge { body.sent(Multipart("a", "b")) }
        tooLarge { body.sent(Multipart(flowOf("a", "b"))).body.toByteString() }
        val send = Endpoint(POST, "post", ok(text())) { multipartStream() }
        val receive = Endpoint(POST, "post", ok(text())) { body }
        val app = routes(receive.server { "ok" })
        assertEquals(Status.Ok, app(send.encode(Multipart(section))).status)
        val extra = section.copy(name = "unknown")
        assertEquals(Status.ContentTooLarge, app(send.encode(Multipart(section, extra))).status)
    }

    @Test
    fun `the header cap counts encoded bytes including the empty line in either mode`() = runTest {
        val name = "文"
        val bytes = "Content-Disposition: form-data; name=\"$name\"\r\n\r\n".encodeToByteArray().size
        val exact = MultipartLimits(maxHeaderBytes = bytes)
        val short = exact.copy(maxHeaderBytes = bytes - 1)
        val field = Field.string(name)
        val part = section.copy(name = name)
        val wire = multipart(field, exact).sent("text").arrives()
        val streamed = multipartStream(exact).sent(Multipart(part)).arrives()
        assertEquals("text", multipart(field, exact).read(streamed.with(Content(streamed.body.toByteString()))))
        assertEquals(1, multipartStream(exact).read(wire).fold(0) { n, _ -> n + 1 })
        tooLarge { multipart(field, short).sent("text") }
        tooLarge { multipart(field, short).read(wire) }
        tooLarge { multipartStream(short).sent(Multipart(part)) }
        tooLarge { multipartStream(short).sent(Multipart(flowOf(part))).body.toByteString() }
        tooLarge { multipartStream(short).read(wire).forEachPart {} }
    }

    @Test
    fun `a larger header budget works beyond the default on both sides`() = runTest {
        val name = "q".repeat(16 * 1024)
        val limits = MultipartLimits(maxHeaderBytes = 20 * 1024)
        val value = multipart(Field.string(name), limits).sent("text").arrives()
        tooLarge { multipartStream().read(value).forEachPart {} }
        assertEquals(name, multipartStream(limits).read(value).fold("") { _, part -> part.name })
    }

    @Test
    fun `custom padding and header bounds are independent across chunks`() = runTest {
        val limits = MultipartLimits(maxHeaderBytes = 48, maxPaddingBytes = 2048)
        val boundary = "b".repeat(70)
        val padding = " ".repeat(2048)
        val type = "multipart/form-data; boundary=$boundary"
        val wire = "--$boundary$padding\r\nContent-Disposition: form-data; name=q\r\n\r\nx\r\n--$boundary--$padding\r\n"
        val incoming = message(wire, type)
        assertEquals(listOf("x"), multipart(fields, limits).read(incoming))
        val split = incoming.with(Content(wire.chunked(13).map { it.encodeToByteString() }.asFlow()))
        assertEquals(1, multipartStream(limits).read(split).fold(0) { n, _ -> n + 1 })
        tooLarge { multipart(fields, limits.copy(maxPaddingBytes = 2047)).read(incoming) }
        tooLarge { multipart(fields, limits.copy(maxHeaderBytes = 1)).read(incoming) }
        val noPadding = multipart(fields, limits.copy(maxPaddingBytes = 0))
        assertEquals(listOf("x"), noPadding.read(noPadding.sent(listOf("x")).arrives()))
        tooLarge { noPadding.read(incoming) }
    }
}
