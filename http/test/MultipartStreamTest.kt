package http

import http.Method.POST
import kotlin.random.Random
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.*
import kotlin.test.*

@OptIn(GeneratedApi::class)
class MultipartStreamTest {
    private val raw = multipartStream()

    // The generated multi-case overload is exercised by the example.
    private fun <A : Any> typed(field: SectionCodec<A>) =
        multipartStream(SectionCases<A>([field.readAs { it }], field::write))

    private fun section(name: String, vararg chunks: String) =
        Section(name, null, null, chunks.asFlow().map { it.encodeToByteString() })

    private fun input(vararg sections: Section) = raw.sent(Multipart(*sections)).arrives()

    @Test fun `a cancelled or partial file reader never takes bytes from its neighbour`() = runTest {
        repeat(64) { seed ->
            val random = Random(seed)
            val state = "seed $seed"
            val file = ByteString(random.nextBytes(random.nextInt(512, 4096)))
            val incoming = input(Section("file", "a.bin", null, flowOf(file)), section("tail", "done"))
            val wire = incoming.body.toByteString().toByteArray()
            var cleanups = 0
            val body = Content(flow {
                try {
                    var start = 0
                    while (start < wire.size) {
                        val end = minOf(wire.size, start + random.nextInt(1, 128))
                        emit(ByteString(wire.copyOfRange(start, end)))
                        start = end
                        if (random.nextBoolean()) yield()
                    }
                } finally {
                    cleanups++
                }
            })
            val parts = raw.read(Incoming(emptyMap(), [], incoming.headers, body))
            val retained = mutableListOf<Section>()
            val paused = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val cancel = seed % 4 == 0
            val reader = launch {
                parts.forEachPart { part ->
                    retained.add(part)
                    if (part.name == "file") {
                        val count = if (cancel) 1 else random.nextInt(0, 64)
                        if (count > 0) {
                            val prefix = Content(part.bytes.take(count).onEach {
                                if (paused.complete(Unit)) resume.await()
                            }).toByteString()
                            assertEquals(file.substring(0, prefix.size), prefix, state)
                        } else paused.complete(Unit)
                    } else {
                        assertFailsWith<IllegalStateException>(state) { retained.first().bytes.collect() }
                        assertEquals("done", Content(part.bytes).decodeToString(), state)
                    }
                }
            }
            paused.await()
            if (random.nextBoolean()) yield()
            if (cancel) reader.cancel() else resume.complete(Unit)
            reader.join()
            assertEquals(cancel, reader.isCancelled, state)
            val names: List<String> = if (cancel) ["file"] else ["file", "tail"]
            assertEquals(names, retained.map { it.name }, state)
            assertEquals(1, cleanups, state)
            for (part in retained) assertFailsWith<IllegalStateException>(state) { part.bytes.collect() }
            assertFailsWith<IllegalStateException>(state) { parts.forEachPart {} }
        }
    }

    @Test
    fun `raw bytes can be read once during the callback and returning skips the rest`() = runTest {
        val parts = raw.read(input(section("a", "first", "rest"), section("b", "ignored"), section("a", "last")))
        val retained = mutableListOf<Section>()
        val names = parts.fold("") { names, part ->
            retained.add(part)
            when (retained.size) {
                1 -> {
                    assertEquals("first", part.bytes.first().decodeToString())
                    assertFailsWith<IllegalStateException> { part.bytes.collect() }
                }
                3 -> {
                    assertFailsWith<IllegalStateException> { retained[1].bytes.collect() }
                    assertEquals("last", Content(part.bytes).decodeToString())
                }
            }
            names + part.name
        }
        assertEquals("aba", names)
        retained.forEach { assertFailsWith<IllegalStateException> { it.bytes.collect() } }
        assertFailsWith<IllegalStateException> { parts.forEachPart {} }
    }

    @Test
    fun `a reader still active when its callback returns cannot take the next section`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val parts = raw.read(input(section("a", "first", "rest"), section("b", "last")))
        val result = CompletableDeferred<Deferred<Unit>>()
        assertFailsWith<IllegalStateException> {
            parts.forEachPart { part ->
                val entered = CompletableDeferred<Unit>()
                result.complete(async {
                    assertFailsWith<IllegalStateException> {
                        part.bytes.collect { entered.complete(Unit); gate.await() }
                    }
                    Unit
                })
                entered.await()
            }
        }
        gate.complete(Unit)
        result.await().await()
    }

    @Test
    fun `a file larger than the default body limit starts before the producer finishes`() = runTest {
        val body = typed(Section.file("blob").byteSize(min = 2L shl 20))
        val started = CompletableDeferred<Unit>()
        val chunk = ByteString(ByteArray(16 shl 10))
        val file = FilePart(null, MediaType.Application.OctetStream, flow {
            emit(chunk)
            started.await()
            repeat(127) { emit(chunk) }
        })
        val parts = body.read(body.sent(Multipart(file)).arrives())
        val bytes = parts.fold(0) { total, part ->
            assertNull(part.filename)
            assertEquals(file.mediaType, part.mediaType)
            part.bytes.fold(total) { n, data -> started.complete(Unit); n + data.size }
        }
        assertEquals(2 shl 20, bytes)
    }

    @Test
    fun `text sections parse one bounded value and ignore unknown sections`() = runTest {
        val score = typed(Section("score", Scalar.int.min(1), limit = 2).range(1..10).maybe())
        val field = score.docs.single().fields.single()
        assertEquals([Constraint.Bounds(1, 10)], field.constraints)
        assertFalse(field.required)
        assertNull(field.occurrences)
        assertEquals(0, score.read(input()).fold(0) { _, value -> value })
        assertEquals(10, score.read(input(section("other", "abc"), section("score", "10"))).fold(0) { _, value -> value })
        assertFailsWith<Rejected> { score.sent(Multipart(0)) }
        for (bad in [section("score", ""), section("score", "11"), section("score", "1").copy(filename = "")]) {
            assertFailsWith<Rejected> { score.read(input(bad)).forEachPart {} }
        }
        val large = assertFailsWith<Rejected> { score.read(input(section("score", "01", "0"))).forEachPart {} }
        assertEquals(Status.ContentTooLarge, large.problems.single().status)
        val latin = Section("name", null, MediaType("text/plain; charset=ISO-8859-1"), flowOf(ByteString(0xe9.toByte())))
        val names = typed(Section.string("name").length(1, 1))
        assertEquals("é", names.read(input(latin)).fold("") { _, value -> value })
        assertFailsWith<IllegalArgumentException> { Section("x", Scalar.int.min(2)).max(1) }
        assertFailsWith<IllegalArgumentException> { Section.int("x").occurs(max = 0) }
    }

    @Test
    fun `an excess case is never delivered and unmet minima are reported together`() = runTest {
        val a = Section.int("a").occurs(2, 2)
        val b = Section.int("b")
        val readers = [a.readAs { it }, b.readAs { it }]
        assertFailsWith<IllegalArgumentException> { SectionCases(readers + readers, a::write) }
        val body = multipartStream(SectionCases(readers, a::write))
        val one = section("a", "1")
        var delivered = 0
        val extra = assertFailsWith<Rejected> {
            body.read(input(one, one, section("a", "bad"))).forEachPart { delivered++ }
        }
        assertEquals(2, delivered)
        assertEquals("expected at most 2, received 3", extra.problems.single().reason)
        val short = assertFailsWith<Rejected> { body.read(input(one)).forEachPart {} }
        assertEquals(["a" to false, "b" to true], short.problems.map { it.name to it.missing })
        assertEquals(Repetition(2, 2, false), body.docs.single().fields.first().occurrences)
    }

    @Test
    fun `a later malformed header cannot hide an earlier section in the same chunk`() = runTest {
        val first = "--b\r\nContent-Disposition: form-data; name=\"x\"\r\n\r\n1\r\n--b\r\n"
        val bad = "broken\r\n\r\n"
        val body = typed(Section.int("x"))
        for (chunks in [[first + bad], [first, bad]]) {
            val stream = Content(chunks.asFlow().map { it.encodeToByteString() })
            val input = Incoming(emptyMap(), [], ["Content-Type" to "multipart/form-data; boundary=b"], stream)
            val delivered = mutableListOf<Int>()
            assertFailsWith<Rejected> { body.read(input).forEachPart { delivered.add(it) } }
            assertEquals([1], delivered)
        }
    }

    @Test
    fun `metadata and byte bounds compose in either order`() = runTest {
        val named = Section.file("x").validate("missing filename") { it.filename != null }
        val body = typed(named.byteSize(max = 2).validate("expected PNG") { it.mediaType == MediaType.Image.Png })
        val file = FilePart("icon.png", MediaType.Image.Png, emptyFlow())
        assertFailsWith<Rejected> { body.sent(Multipart(file.copy(filename = null))) }
        val bad = section("x").copy(filename = "icon.png")
        val failure = assertFailsWith<Rejected> { body.read(input(bad)).forEachPart {} }
        assertEquals("expected PNG", failure.problems.single().reason)
        val large = file.copy(bytes = flowOf("abc".encodeToByteString()))
        assertFailsWith<Rejected> { body.sent(Multipart(large)).body.toByteString() }
    }

    @Test
    fun `known cases are checked before opening files and a producer checks as it sends`() = runTest {
        val body = typed(Section.file("x").byteSize(1, 1).occurs(1, 2))
        var opened = 0
        val file = FilePart("a", null, flow { opened++; emit("x".encodeToByteString()) })
        assertFailsWith<Rejected> { body.sent(Multipart(file, file, file)) }
        assertEquals(0, opened)
        val request = body.sent(Multipart(flowOf(file, file, file)))
        assertFailsWith<Rejected> { request.body.toByteString() }
        assertEquals(2, opened)
        assertFailsWith<Rejected> { body.sent(Multipart(emptyFlow())).body.toByteString() }
        val oversized = file.copy(bytes = flowOf("xx".encodeToByteString()))
        assertFailsWith<Rejected> { body.sent(Multipart(oversized)).body.toByteString() }
    }

    @Test
    fun `skipped and partially read files still enforce byte bounds after a caught failure`() = runTest {
        val body = typed(Section.file("x").byteSize(1, 2))
        val file = section("x", "a", "bc")
        val short = assertFailsWith<Rejected> { body.read(input(section("x"))).forEachPart {} }
        assertEquals(Status.BadRequest, short.problems.single().status)
        for (how in 0..2) {
            val tooLarge = assertFailsWith<Rejected> {
                body.read(input(file)).forEachPart {
                    when (how) {
                        1 -> it.bytes.first()
                        2 -> assertFailsWith<Rejected> { it.bytes.collect() }
                    }
                }
            }
            assertEquals(Status.ContentTooLarge, tooLarge.problems.single().status)
        }
    }

    @Test
    fun `a stream limit includes unknown sections and framing even if the handler skips the body`() = runTest {
        val request = Endpoint(POST, "send", ok(text())) { raw }
            .encode(Multipart(section("unknown", "abc"), section("n", "42")))
        val length = request.body.toByteString().size.toLong()
        val knownFields = typed(Section.int("n"))
        for (limit in [length, length - 1]) {
            val expected = if (limit == length) Status.Ok else Status.ContentTooLarge
            val known = Endpoint(POST, "send", ok(text())) { knownFields.limit(limit) }
            val dynamic = Endpoint(POST, "send", ok(text())) { raw.limit(limit) }
            assertEquals(expected, routes(known.server { "ok" })(request).status)
            assertEquals(expected, routes(dynamic.server { "ok" })(request).status)
        }
    }

    @Test
    fun `only success requires finishing an unread typed stream`() = runTest {
        val endpoint = Endpoint(POST, "send", ok(text()), case(Status.Conflict, text())) { typed(Section.int("n")) }
        val ignore = routes(endpoint.server { "ok" })
        val caught = routes(endpoint.server { parts ->
            assertFailsWith<Unreadable> { parts.forEachPart {} }
            "ok"
        })
        val reject = routes(endpoint.server { raise("no") })
        val send = Endpoint(POST, "send", ok(text())) { raw }
        val invalid = send.encode(Multipart(section("n", "bad")))
        assertEquals(Status.BadRequest, ignore(invalid).status)
        assertEquals(Status.BadRequest, caught(invalid).status)
        assertEquals(Status.Conflict, reject(invalid.copy(body = Content(flow { error("must stay unread") }))).status)
    }

    @Test
    fun `a handler failure or cancellation stops the producer and transport failures keep their cause`() = runTest {
        val body = typed(Section.file("x").occurs(min = 2))
        for (error in [IllegalArgumentException("storage"), CancellationException("stopped")]) {
            var stopped = false
            val file = Section("x", null, null, flow {
                try {
                    emit("chunk".encodeToByteString())
                    awaitCancellation()
                } finally {
                    stopped = true
                }
            })
            val thrown = assertFails { body.read(input(file)).forEachPart { it.bytes.collect { throw error } } }
            assertEquals(error.message, thrown.message)
            assertTrue(stopped)
        }
        val broken = section("x").copy(bytes = flow { throw IllegalArgumentException("transport") })
        val failure = assertFailsWith<IllegalArgumentException> { body.read(input(broken)).forEachPart {} }
        assertEquals("transport", failure.message)
    }
}
