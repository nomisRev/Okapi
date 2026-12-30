package writes

import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.write.*
import kotlinx.coroutines.test.runTest
import products.*
import kotlin.test.*

class IfMatchTest {
    private val id: Long = 1
    private val input = Change(id, IfMatch(EntityTag.strong("v1")), NewProduct("Split keyboard"))
    private val request = change.encode(input)
    private var calls = 0
    private val app = routes(changeRoute { key, name, accepts ->
        calls++
        if (key == id && accepts(1)) UpdateProduct.Updated(Product(key, name, 2)) else UpdateProduct.VersionMismatch
    })

    @Test
    fun requiredAndMalformed() = runTest {
        val fields = request.headers.without("If-Match")
        assertTrue(ifMatch().docs.single().required)
        assertEquals(428, app(request.copy(headers = fields)).status.code)
        for (invalid in ["v1", "\"v1\", *", "\"v1\", broken", "\"unfinished"]) {
            assertEquals(400, app(request.copy(headers = fields + ("If-Match" to invalid))).status.code)
        }
        assertEquals(0, calls)
    }

    @Test
    fun optionalOnlyMakesAbsenceNullable() = runTest {
        val endpoint = Endpoint(Method.PUT, "optional", noContent()) { ifMatch().optional() }
        var seen = 0
        val route = routes(endpoint.server { value -> assertNull(value); seen++ })
        assertFalse(ifMatch().optional().docs.single().required)
        val missing = endpoint.encode(null)
        assertEquals(204, route(missing).status.code)
        assertEquals(400, route(missing.copy(headers = ["If-Match" to "v1"])).status.code)
        assertEquals(1, seen)
    }

    @Test
    fun wildcardAndEmptyListAreDistinct() = runTest {
        assertTrue(IfMatch.Any.matches(Validators()))
        assertFalse(IfMatch.Any.matches(null))
        assertFalse(IfMatch.None.matches(Validators()))
        assertFalse(input.expected.matches(Validators()))
        val send = change.client(HttpClient(app))
        assertEquals(2, either { send(input.copy(expected = IfMatch.Any)) }.getOrNull()?.version)
        val missingId: Long = 2
        assertEquals(RenameError.Mismatch,
            either { send(input.copy(id = missingId, expected = IfMatch.Any)) }.leftOrNull())
        assertEquals(RenameError.Mismatch, either { send(input.copy(expected = IfMatch.None)) }.leftOrNull())
    }

    @Test
    fun listsCombineAcrossLinesWithoutSplittingQuotedCommas() = runTest {
        val list = IfMatch(EntityTag.strong("a,b"), EntityTag.weak("v1"), EntityTag.strong("v1"))
        assertEquals("\"a,b\", W/\"v1\", \"v1\"", change.encode(input.copy(expected = list)).headers["If-Match"])
        val headers = request.headers.without("If-Match") +
            ("If-Match" to "\"a,b\",, W/\"v1\"") + ("if-match" to "\"v1\"")
        assertEquals(200, app(request.copy(headers = headers)).status.code)
        val capture = routes(change.server { received ->
            assertEquals(list, received.expected)
            assertEquals(listOf("a,b", "v1"), received.expected.fold({ fail("unexpected wildcard") }) { tags ->
                tags.map { it.revision }
            })
            Product(id, "captured", 1)
        })
        assertEquals(200, capture(request.copy(headers = headers)).status.code)
    }

    @Test
    fun strongPositiveAndWeakNegativeComparison() = runTest {
        val send = change.client(HttpClient(app))
        for (expected in [IfMatch(EntityTag.weak("v1")), IfMatch(EntityTag.strong("v01"))]) {
            assertEquals(RenameError.Mismatch, either { send(input.copy(expected = expected)) }.leftOrNull())
        }
        for (excluded in [EntityTags.Any, EntityTags(EntityTag.weak("v1"))]) {
            assertEquals(RenameError.Mismatch, either { send(input.copy(excluded = excluded)) }.leftOrNull())
        }
        assertEquals(2, either { send(input.copy(excluded = EntityTags(EntityTag.weak("v2")))) }.getOrNull()?.version)
    }
}
