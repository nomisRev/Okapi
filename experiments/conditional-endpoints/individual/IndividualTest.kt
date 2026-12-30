package individual

import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.write.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import products.*
import writes.change

class IndividualTest {
    private val id: Long = 1
    private val now = Instant.fromEpochSeconds(100)
    private val old = Instant.fromEpochSeconds(99)
    private val first = EntityTags(EntityTag.strong("v1"))
    private val rename = Edit(id, NewProduct("Split keyboard"))

    private class Shop(private var modified: Instant?) : DatedChanges {
        private val lock = Mutex()
        var product = Product(1L, "Keyboard", 1)
            private set

        override suspend fun rename(id: Long, name: String, accepts: (Int, Instant?) -> Boolean): UpdateProduct =
            lock.withLock {
                if (id != product.id || !accepts(product.version, modified)) UpdateProduct.VersionMismatch
                else {
                    product = product.copy(name = name, version = product.version + 1)
                    modified = modified?.let { Instant.fromEpochSeconds(it.epochSeconds + 1) }
                    UpdateProduct.Updated(product)
                }
            }
    }

    @Test
    fun individualPartsDescribeDifferentPresencePolicies() = runTest {
        fun Endpoint<*, *, *>.fields() = input.docs.filter { it.location == In.Header }.associate { it.name to it.required }
        assertEquals(mapOf("If-Match" to true, "If-None-Match" to false), change.fields())
        assertEquals(mapOf("If-Match" to false, "If-None-Match" to false, "If-Unmodified-Since" to false), edit.fields())
        val request = edit.encode(rename)
        val strict = routes(change.server { fail("missing tag") })
        assertEquals(428, strict(request).status.code)
        val optional = routes(editRoute(Shop(now)))
        for (field in ["If-Match", "If-None-Match"]) {
            assertEquals(400, optional(request.copy(headers = request.headers + (field to "invalid"))).status.code)
        }
        assertEquals(200, optional(request).status.code)
    }

    @Test
    fun dateOnlyEditsCompareUnderTheLock() = runTest {
        val store = Shop(now)
        val send = edit.client(HttpClient(routes(editRoute(store))))
        val input = rename.copy(unmodifiedSince = now)
        assertEquals("Thu, 01 Jan 1970 00:01:40 GMT", edit.encode(input).headers["If-Unmodified-Since"])
        assertEquals(2, either { send(input) }.getOrNull()?.version)
        assertEquals(RenameError.Mismatch, either { send(input) }.leftOrNull())
        assertEquals(Product(id, "Split keyboard", 2), store.product)
    }

    @Test
    fun invalidRepeatedOrUnavailableDatesAreIgnored() = runTest {
        val request = edit.encode(rename)
        val name = "If-Unmodified-Since"
        val stale = "Thu, 01 Jan 1970 00:01:39 GMT"
        val app = routes(editRoute(Shop(now)))
        assertEquals(412, app(request.copy(headers = request.headers + (name to stale))).status.code)
        assertEquals(200, app(request.copy(headers = request.headers + (name to "broken"))).status.code)
        assertEquals(200, app(request.copy(headers = request.headers + (name to stale) + (name to stale))).status.code)
        val undated = routes(editRoute(Shop(null)))
        assertEquals(200, undated(request.copy(headers = request.headers + (name to stale))).status.code)
    }

    @Test
    fun positiveTagsSupersedeDatesWhileExclusionsStillApply() = runTest {
        val send = edit.client(HttpClient(routes(editRoute(Shop(now)))))
        val input = rename.copy(expected = first, unmodifiedSince = old)
        val excluded = EntityTags(EntityTag.weak("v1"))
        assertEquals(RenameError.Mismatch, either { send(input.copy(excluded = excluded)) }.leftOrNull())
        assertEquals(2, either { send(input) }.getOrNull()?.version)
        assertEquals(RenameError.Mismatch, either { send(input) }.leftOrNull())
    }

    @Test
    fun swappingTwoNullableTagPartsCompilesAndReversesAWriteDecision() = runTest {
        val swapped = Endpoint(Method.PUT, "products" / Path.long("id"), noContent()) { path ->
            Parts.Edit(path, json(), ifNoneMatch().optional(), ifMatch().optional(), ifUnmodifiedSince())
        }
        val input = rename.copy(expected = first)
        assertEquals("\"v1\"", edit.encode(input).headers["If-Match"])
        assertEquals("\"v1\"", swapped.encode(input).headers["If-None-Match"])
        val app = routes(editRoute(Shop(now)))
        assertEquals(412, app(swapped.encode(input)).status.code)
        assertEquals(200, app(edit.encode(input)).status.code)
    }
}
