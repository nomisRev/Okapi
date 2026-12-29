package comparison

import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

val variants = listOf(::explicitRoute, ::transformedRoute, ::versionedRoute, ::scopedRoute, ::directRoute)
val flowers = Selection("flowers")
val expected = Catalogue("flowers", "tulip", 1)

class ComparisonTest {
    @Test
    fun `the transformed endpoint preserves the document and request bytes`() {
        val info = ApiInfo("Shops", "1")
        val document = openApi(info, [explicit])
        for (make in variants) {
            assertEquals(document, openApi(info, [make(Store()).operation]))
        }
        val check = Conditions.revalidate(Validators(EntityTag.weak("v1")))
        assertEquals(explicit.encode(RequestA("flowers", "fr", check)),
            catalogue.wire.encode(ReadRequest(Selection("flowers", "fr"), check)))
    }

    @Test
    fun `both client signatures read all servers and the cached client still returns a catalogue`() = runTest {
        for (make in variants) {
            val store = Store()
            val client = HttpClient(routes(make(store)))
            val control = explicit.client(client)
            val (read, cached, check) = Clients(client)
            val first = assertIs<Conditional.Found<Catalogue>>(either { control(RequestA("flowers")) }.getOrNull())
            assertEquals(expected, first.value)
            val validate = Conditions.revalidate(first.metadata.validators)
            assertIs<Conditional.NotModified>(either { check(flowers, validate) }.getOrNull())
            assertEquals(1, store.renders)
            assertEquals(expected, either { read(flowers) }.getOrNull())
            repeat(2) { assertEquals(expected, either { cached(flowers) }.getOrNull()) }
            assertEquals(4, store.lookups)
            assertEquals(3, store.renders)
            assertEquals(Failure.Missing, either { read(Selection("unknown")) }.leftOrNull())
            val requireMatch = Conditions(ifMatch = EntityTags(EntityTag.strong("v0")))
            assertEquals(Conditional.PreconditionFailed, either { check(flowers, requireMatch) }.getOrNull())
            assertEquals(3, store.renders)
        }
    }

    @Test
    fun `a different language is a different representation even at the same revision`() = runTest {
        for (make in variants) {
            val store = Store()
            val read = Clients(HttpClient(routes(make(store)))).cached
            assertEquals(expected, either { read(flowers) }.getOrNull())
            val french = either { read(Selection("flowers", "fr")) }.getOrNull()
            assertEquals("tulipe", french?.product)
            assertEquals(2, store.renders)
        }
    }

    @Test
    fun `expiration revalidates without a render and a later revision replaces the value`() = runTest {
        val clock = object : Clock {
            var time = Instant.parse("2026-01-01T00:00:00Z")
            override fun now() = time
        }
        for (make in variants) {
            val store = Store()
            val read = catalogue.client(HttpClient(routes(make(store))).with(cache(clock = clock)))
            assertEquals(expected, either { read(flowers) }.getOrNull())
            clock.time += 5.minutes
            assertEquals(expected, either { read(flowers) }.getOrNull())
            assertEquals(2, store.lookups)
            assertEquals(1, store.renders)
            clock.time += 5.minutes
            store.revision++
            assertEquals(expected.copy(revision = 2), either { read(flowers) }.getOrNull())
            assertEquals(2, store.renders)
        }
    }

    @Test
    fun `a plain call cannot invent a body or ignore a failed precondition`() = runTest {
        for (status in [Status.NotModified, Status.PreconditionFailed]) {
            val read = catalogue.client(HttpClient { Response(status) })
            val error = assertFailsWith<UnexpectedStatus> { either { read(flowers) } }
            assertEquals(status, error.status)
        }
    }

    @Test
    fun `unsupported transformations fail at construction`() {
        assertFailsWith<IllegalArgumentException> { Endpoint(Method.POST, "new", ok(json<Catalogue>())).conditional() }
        assertFailsWith<IllegalArgumentException> { Endpoint(Method.GET, "health", noContent()).conditional() }
        assertFailsWith<IllegalArgumentException> { Endpoint(Method.GET, "stream", ok(stream())).conditional() }
        assertFailsWith<IllegalArgumentException> { catalogue.wire.conditional() }
        assertFailsWith<IllegalStateException> {
            Endpoint(Method.GET, "dup", ok(json<Catalogue>()), case(Status.PreconditionFailed)).conditional()
        }
        assertFailsWith<IllegalStateException> {
            Endpoint(Method.GET, "dup", ok(json<Catalogue>())) { Header.string("If-None-Match") }.conditional()
        }
    }
}
