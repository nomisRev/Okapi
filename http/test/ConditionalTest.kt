package http.cache

import http.*
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.encodeToByteString
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ConditionalTest {
    private val now = Instant.parse("2026-12-19T12:02:00.789Z")
    private val tag = EntityTag.strong("v,1")
    private val current = Validators(tag, now)
    private val metadata = CacheMetadata(current, CacheControl.maxAge(20.seconds), ["Accept"],
        expires = now + 20.seconds, date = now, contentLocation = "/catalogue")
    private val catalogue = Endpoint(Method.GET, "catalogue", conditional(text())) { conditions() }

    @Test
    fun `one endpoint renders only the 200 and carries the same fields on the 304`() = runTest {
        var renders = 0
        val app = routes(catalogue.server { request -> request.respond(metadata) { renders++; "first" } })
        val get = catalogue.client(HttpClient(app))
        val found = assertIs<Conditional.Found<String>>(get(Conditions()))
        assertEquals("first", found.value)
        val check = Conditions.revalidate(found.metadata.validators)
        val unchanged = assertIs<Conditional.NotModified>(get(check))
        assertEquals(tag, unchanged.metadata.validators.tag)
        assertEquals(20.seconds, unchanged.metadata.control.maxAge)
        assertEquals(Conditional.PreconditionFailed, get(Conditions(ifMatch = EntityTags(EntityTag.weak("v,1")))))
        for (method in [Method.GET, Method.HEAD]) {
            val reply = app(catalogue.encode(check).copy(method = method))
            assertEquals(Status.NotModified, reply.status)
            assertEquals(Content.Empty, reply.body)
            assertNull(reply.headers["Content-Length"])
            metadata.headers.forEach { name, value -> assertEquals(value, reply.headers[name]) }
        }
        assertEquals(1, renders)
    }

    @Test
    fun `an explicit HEAD uses the same conditions with no content case`() = runTest {
        val head = Endpoint(Method.HEAD, "catalogue", conditional()) { conditions() }
        val read = head.client(HttpClient(routes(head.server { request -> request.respond(metadata) { Unit } })))
        val found = assertIs<Conditional.Found<Unit>>(read(Conditions()))
        assertIs<Conditional.NotModified>(read(Conditions.revalidate(found.metadata.validators)))
    }

    @Test
    fun `tag lists use opaque bytes and conditions follow RFC precedence`() {
        fun decide(headers: Headers, version: Validators = current) = Conditions.read(headers, now).evaluate(version)
        val old = "Sun, 06 Nov 1994 08:49:37 GMT"
        val same = "Sat, 19 Dec 2026 12:02:00 GMT"
        assertEquals(Decision.PreconditionFailed, decide(["If-Match" to "\"V,1\"", "If-None-Match" to "*"]))
        assertEquals(Decision.PreconditionFailed, decide(["If-Unmodified-Since" to old, "If-None-Match" to "*"]))
        assertEquals(Decision.Proceed, decide(["If-Match" to tag.toString(), "If-Unmodified-Since" to old]))
        assertEquals(Decision.Proceed, decide(["If-None-Match" to "\"old\"", "If-Modified-Since" to same]))
        assertEquals(Decision.NotModified, decide(["If-None-Match" to "\"other\"",
            "If-None-Match" to "\"ends\\\", W/$tag"]))
        assertEquals(Decision.NotModified, decide(["If-Modified-Since" to same]))
        assertEquals(Decision.Proceed, decide(["If-Modified-Since" to "invalid"]))
        assertEquals(Decision.Proceed, decide(["If-Modified-Since" to same], Validators()))
        assertEquals(Decision.NotModified, decide(["If-Match" to "*", "If-None-Match" to "*"], Validators()))
        assertEquals(Decision.Proceed, decide(["If-None-Match" to "*, \"oops\""]))
        assertFailsWith<IllegalArgumentException> { EntityTag.weak("\"other\"") }
    }

    @Test
    fun `static replicas compare the selected coding and revision`() = runTest {
        val fallback: HttpHandler = { Response(Status.NotFound) }
        fun mount(revision: String, br: Boolean) = fallback.with(staticFiles([], buildMap<List<String>, kotlinx.io.bytestring.ByteString> {
            put(["a"], "plain".encodeToByteString())
            put(["a.gz"], "gzip".encodeToByteString())
            if (br) put(["a.br"], "br".encodeToByteString())
        }, Precompressed(revision)))
        val request = Request(Method.GET, ["a"], headers = ["Accept-Encoding" to "br, gzip"])
        val first = mount("v1", true)(request)
        val check = request.copy(headers = request.headers + ("If-None-Match" to first.headers["ETag"]!!))
        assertEquals(Status.NotModified, mount("v1", true)(check).status)
        assertEquals(Status.Ok, mount("v2", true)(check).status)
        val gzip = mount("v1", false)(check)
        assertEquals(Status.Ok, gzip.status)
        assertEquals("gzip", gzip.headers["Content-Encoding"])
    }

    @Test
    fun `HTTP dates accept obsolete syntax and render whole seconds`() {
        assertEquals(Instant.parse("1994-11-06T08:49:37Z"), httpDate("Sunday, 06-Nov-94 08:49:37 GMT", now))
        assertEquals("Sat, 19 Dec 2026 12:02:00 GMT", now.httpDate())
        assertEquals(now.epochSeconds, httpDate("Sat Dec 19 12:02:00 2026", now)?.epochSeconds)
        assertEquals("Wed, 31 Dec 1969 23:59:59 GMT", Instant.fromEpochSeconds(-1).httpDate())
        assertNull(httpDate("invalid", now))
    }
}
