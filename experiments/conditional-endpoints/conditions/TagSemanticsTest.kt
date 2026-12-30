package writes

import http.*
import http.cache.*
import http.cache.experiment.write.*
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlin.time.Instant

class TagSemanticsTest {
    private val current = Validators(EntityTag.strong("v1"), Instant.fromEpochSeconds(100))

    @Test
    fun aNegativeHitDependsOnMethod() {
        val tags = EntityTags(EntityTag.weak("v1"))
        val reject = Conditions(ifNoneMatch = tags)
        assertEquals(Decision.NotModified, reject.evaluate(current))
        assertFalse(reject.allowsWrite(current))
        assertTrue(reject.allowsWrite(null))
        assertFalse(Conditions(ifMatch = tags).allowsWrite(current))
        assertFalse(Conditions(ifNoneMatch = EntityTags.Any).allowsWrite(Validators()))
        assertTrue(Conditions(ifNoneMatch = EntityTags.Any).allowsWrite(null))
    }

    @Test
    fun positiveTagsSupersedeDatesAndNegativeTagsStillVeto() {
        val old = Instant.fromEpochSeconds(50)
        val tag = EntityTags(EntityTag.strong("v1"))
        assertFalse(Conditions(ifUnmodifiedSince = old).allowsWrite(current))
        assertTrue(Conditions(ifMatch = tag, ifUnmodifiedSince = old).allowsWrite(current))
        assertFalse(Conditions(ifMatch = tag, ifUnmodifiedSince = old, ifNoneMatch = tag).allowsWrite(current))
        assertTrue(Conditions(ifModifiedSince = Instant.fromEpochSeconds(120)).allowsWrite(current))
    }

    @Test
    fun emptyTagsSurviveDecodingAndCannotMatch() = runTest {
        val get = Endpoint(Method.GET, "check", noContent()) { conditions() }
        val put = Endpoint(Method.PUT, "check", noContent()) { ifMatch().optional() }
        val app = routes(
            get.server { fields ->
                assertEquals(EntityTags.None, fields.ifMatch)
                assertEquals(Decision.PreconditionFailed, fields.evaluate(current))
            },
            put.server { tags ->
                assertEquals(EntityTags.None, tags)
                assertFalse(Conditions(ifMatch = tags).allowsWrite(current))
            }
        )
        assertNotEquals(EntityTags.None, EntityTags.Any)
        assertEquals(204, app(get.encode(Conditions(ifMatch = EntityTags.None))).status.code)
        assertEquals(204, app(put.encode(EntityTags.None)).status.code)
        assertEquals(400, app(put.encode(null).copy(headers = ["If-Match" to "broken"])).status.code)
    }

    @Test
    fun leavingProblemStatusesAlonePreservesMediaTypeFailures() = runTest {
        val app = routes(change.server { fail("unexpected handler") })
        val id: Long = 1
        val req = change.encode(Change(id, EntityTags.Any, products.NewProduct("A")))
        val bad = req.headers.without("Content-Type") + ("Content-Type" to "image/png")
        assertEquals(415, app(req.copy(headers = bad)).status.code)
        assertEquals(428, app(req.copy(headers = req.headers.without("If-Match"))).status.code)
        assertEquals(400, app(req.copy(headers = bad.without("If-Match"))).status.code)
    }

    @Test
    fun optionalGivesControlOverWhenAbsenceMatters() = runTest {
        val endpoint = Endpoint(Method.PUT, "change", noContent(), case(Status.PreconditionRequired)) { ifMatch().optional() }
        var seen = 0
        val app = routes(endpoint.server { expected ->
            seen++
            if (expected == null) raise(Unit)
        })
        val missing = endpoint.encode(null)
        assertEquals(428, app(missing).status.code)
        assertEquals(400, app(missing.copy(headers = ["If-Match" to "broken"])).status.code)
        assertEquals(1, seen)
    }
}
