package comparison

import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.ReadRequest
import http.cache.experiment.direct.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlinx.io.bytestring.*

private val report = Endpoint(Method.GET, path, ok(stream(MediaType.Text.Plain)), failures) { shop ->
    Parts.Selection(shop = shop, language = language)
}.conditional()
private val reportSelection = Selection("flowers")
private val unchanged = ReadRequest(reportSelection, Conditions.revalidate(Validators(EntityTag.weak("flowers-tulip-1"))))
private val mismatch = ReadRequest(reportSelection, Conditions(ifMatch = EntityTags(EntityTag.strong("v0"))))

// A stand-in for an immutable, version-addressable export. Each collection owns its handle.
private class Exports {
    val store = Store()
    var opened = 0
    var closed = 0
    var prepared = 0
    var beforeSecond: suspend () -> Unit = {}

    val route = report.responding(Failure.Unacceptable) { input, respond ->
        val snapshot = store.snapshot(input)
        respond(CacheMetadata(Validators(snapshot.etag), lifetime, vary)) {
            prepared++
            flow {
                opened++
                try {
                    val value = snapshot.render()
                    emit(value.product.encodeToByteString())
                    beforeSecond()
                    emit(value.revision.toString().encodeToByteString())
                } finally {
                    closed++
                }
            }
        }
    }
    val client = HttpClient(routes(route))
    val read = report.valueStream(client)
    val check = report.streaming(client)
}

private suspend fun Flow<ByteString>.textValue(): String = toList().joinToString("") { it.decodeToString() }

class StreamTest {
    @Test
    fun `the transformed stream describes the same operation as explicit conditions`() {
        val explicit = Endpoint(Method.GET, path, conditional(stream(MediaType.Text.Plain)), failures) { shop ->
            Parts.RequestA(shop = shop, language = language, conditions = conditions())
        }
        val info = ApiInfo("Reports", "1")
        assertEquals(openApi(info, [explicit]), openApi(info, [Exports().route.operation]))
        assertEquals(explicit.encode(RequestA("flowers", "en", mismatch.conditions)), report.encode(mismatch))
    }

    @Test
    fun `an empty streamed 200 differs from a 304 and can be cached`() = runTest {
        val store = Store()
        var collected = 0
        val route = report.responding(Failure.Unacceptable) { input, respond ->
            val selected = store.snapshot(input)
            respond.stream(CacheMetadata(Validators(selected.etag), lifetime, vary)) { collected++ }
        }
        val http = HttpClient(routes(route)).with(cache())
        val check = report.streaming(http)
        assertEquals(true, either { check(unchanged) { it is Conditional.NotModified } }.getOrNull())
        assertEquals(0, collected)
        val read = report.valueStream(http)
        repeat(2) { assertEquals("", either { read(reportSelection) { it.textValue() } }.getOrNull()) }
        assertEquals(1, collected)
        assertEquals(2, store.lookups)
    }

    @Test
    fun `typed controls and lookup failures skip both flow construction and collection`() = runTest {
        val exports = Exports()
        val check = exports.check
        assertEquals(true, either { check(unchanged) { it is Conditional.NotModified } }.getOrNull())
        assertEquals(true, either { check(mismatch) { it == Conditional.PreconditionFailed } }.getOrNull())
        val missing = ReadRequest(Selection("missing"), unchanged.conditions)
        assertEquals(Failure.Missing, either { check(missing) { fail("unexpected success") } }.leftOrNull())
        val refused = Request(Method.GET, ["catalogues", "flowers"], headers = [
            "If-None-Match" to "*", "Accept-Encoding" to "*;q=0, identity;q=0",
        ])
        assertEquals(Status.NotAcceptable, routes(exports.route)(refused).status)
        assertEquals(4, exports.store.lookups)
        assertEquals(0, exports.prepared)
        assertEquals(0, exports.opened)
    }

    @Test
    fun `the response retains the selected revision across a concurrent update`() = runTest {
        val exports = Exports()
        val value = either {
            exports.check(ReadRequest(reportSelection)) { result ->
                val found = assertIs<Conditional.Found<Flow<ByteString>>>(result)
                assertEquals(1, exports.prepared)
                assertEquals(0, exports.opened)
                exports.store.revision++
                assertEquals(EntityTag.weak("flowers-tulip-1"), found.metadata.validators.tag)
                found.value.textValue()
            }
        }
        assertEquals("tulip1", value.getOrNull())
        assertEquals(1, exports.closed)
    }

    @Test
    fun `a scoped responder can still leak a closed transaction into a producer`() = runTest {
        val store = Store()
        val bad = report.responding(Failure.Unacceptable) { input, respond ->
            store.transaction(input) { row ->
                respond.stream(CacheMetadata(Validators(row.etag), lifetime, vary)) { emit(row.render().product.encodeToByteString()) }
            }
        }
        val client = HttpClient(routes(bad))
        val check = report.streaming(client)
        assertEquals(true, either { check(unchanged) { it is Conditional.NotModified } }.getOrNull())
        val read = report.valueStream(client)
        val problem = assertFailsWith<IllegalStateException> {
            either { read(reportSelection) { it.textValue() } }
        }
        assertEquals("The read transaction is closed", problem.message)
        assertEquals(2, store.closed)
    }

    @Test
    fun `a producer can own its cursor until early completion`() = runTest {
        val store = Store()
        val route = report.responding(Failure.Unacceptable) { input, respond ->
            val selected = store.snapshot(input)
            respond.stream(CacheMetadata(Validators(selected.etag), lifetime, vary)) {
                store.transaction(input) { row ->
                    // A production store would open the exact selected revision.
                    check(row.etag == selected.etag)
                    emit(row.render().product.encodeToByteString())
                    fail("unexpected second read")
                }
            }
        }
        val read = report.valueStream(HttpClient(routes(route)))
        assertEquals("tulip", either { read(reportSelection) { it.first().decodeToString() } }.getOrNull())
        assertEquals(1, store.closed)
    }

    @Test
    fun `partial reads do not populate the cache and a completed read does`() = runTest {
        val exports = Exports()
        val read = report.valueStream(exports.client.with(cache()))
        assertEquals("tulip", either { read(reportSelection) { it.first().decodeToString() } }.getOrNull())
        assertEquals(1, exports.closed)
        repeat(2) { assertEquals("tulip1", either { read(reportSelection) { it.textValue() } }.getOrNull()) }
        assertEquals(2, exports.opened)
        assertEquals(2, exports.closed)
    }

    @Test
    fun `cancellation releases the suspended producer and allows retry`() = runTest {
        val exports = Exports()
        val read = report.valueStream(exports.client.with(cache()))
        val started = CompletableDeferred<Unit>()
        exports.beforeSecond = {
            started.complete(Unit)
            awaitCancellation()
        }
        val request = launch {
            val result = either { read(reportSelection) { it.textValue() } }
            fail("Expected cancellation while reading the second chunk. Received $result")
        }
        started.await()
        request.cancelAndJoin()
        assertEquals(1, exports.closed)
        exports.beforeSecond = {}
        assertEquals("tulip1", either { read(reportSelection) { it.textValue() } }.getOrNull())
        assertEquals(2, exports.opened)
        assertEquals(2, exports.closed)
    }

    @Test
    fun `a failure after the first chunk ends the stream and skips caching`() = runTest {
        val exports = Exports()
        val read = report.valueStream(exports.client.with(cache()))
        exports.beforeSecond = { error("cursor failed") }
        val failure = assertFailsWith<IllegalStateException> { either { read(reportSelection) { it.textValue() } } }
        assertEquals("cursor failed", failure.message)
        assertEquals(1, exports.closed)
        exports.beforeSecond = {}
        assertEquals("tulip1", either { read(reportSelection) { it.textValue() } }.getOrNull())
        assertEquals(2, exports.opened)
    }

    @Test
    fun `a nested stream still requires a callback and can be consumed only once`() = runTest {
        val exports = Exports()
        assertFailsWith<IllegalStateException> { report.client(exports.client) }
        assertFailsWith<IllegalStateException> { report.valueClient(exports.client) }
        assertFailsWith<IllegalStateException> { report.conditionalClient(exports.client) }
        val escaped = either {
            exports.read(reportSelection) {
                assertEquals("tulip1", it.textValue())
                assertFailsWith<StreamConsumed> { it.first() }
                it
            }
        }
        val source = assertNotNull(escaped.getOrNull())
        assertFailsWith<StreamOver> { source.first() }
        assertEquals(1, exports.closed)
    }

    @Test
    fun `discarding an unread 200 starts then releases its producer in process`() = runTest {
        val exports = Exports()
        assertEquals(Unit, either { exports.read(reportSelection) { Unit } }.getOrNull())
        assertEquals(1, exports.opened)
        assertEquals(1, exports.closed)
    }
}
