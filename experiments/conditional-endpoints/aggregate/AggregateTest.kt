package aggregate

import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.aggregate.*
import http.cache.experiment.write.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Instant
import products.*

class AggregateTest {
    private val id: Long = 1
    private val tag = EntityTag.strong("v1")
    private val current = Validators(tag, Instant.fromEpochSeconds(100))
    private val before = Instant.fromEpochSeconds(50)
    private val body = NewProduct("Split keyboard")
    private val edit = RequiredEdit(id, WriteConditions(EntityTags(tag)), body)
    private var calls = 0

    private fun store(fields: Validators?) = Store { key, name, accepts ->
        calls++
        if (accepts(fields)) UpdateProduct.Updated(Product(key, name, 2)) else UpdateProduct.VersionMismatch
    }

    @Test
    fun clientSeesRequiredAndOptionalConditions() = runTest {
        val send = required.client(HttpClient(routes(requiredRoute(store(current)))))
        assertEquals(2, either { send(edit) }.getOrNull()?.version)
        val veto = WriteConditions(EntityTags(tag), ifNoneMatch = EntityTags(EntityTag.weak("v1")))
        assertEquals(RenameError.Mismatch, either { send(edit.copy(conditions = veto)) }.leftOrNull())
        val update = optional.client(HttpClient(routes(optionalRoute(store(current)))))
        assertEquals(2, either { update(OptionalEdit(id, WriteConditions(null), body)) }.getOrNull()?.version)
        val expired = WriteConditions(null, ifUnmodifiedSince = before)
        assertEquals(RenameError.Mismatch, either { update(OptionalEdit(id, expired, body)) }.leftOrNull())
        val superseded = WriteConditions(EntityTags(tag), ifUnmodifiedSince = before)
        assertEquals(2, either { update(OptionalEdit(id, superseded, body)) }.getOrNull()?.version)
    }

    @Test
    fun tagPresenceIsDocumentedAndFieldIdentityIsCheckedAtConstruction() {
        val requiredPart = conditions(ifMatch = ifMatch())
        val optionalPart = conditions(ifMatch = ifMatch().optional())
        assertEquals(listOf("If-Match"), requiredPart.docs.filter { it.required }.map { it.name })
        assertTrue(optionalPart.docs.none { it.required })
        val document = openApi(ApiInfo("Products", "1"), [optional]).toString()
        for (field in ["If-Match", "If-None-Match", "If-Unmodified-Since"]) assertContains(document, field)
        assertFalse(document.contains("If-Modified-Since"))
        // TagPart has no type-level header name. Even a swapped field compiles.
        assertFailsWith<IllegalArgumentException> { conditions(ifMatch = ifNoneMatch()) }
        assertFailsWith<IllegalArgumentException> { conditions(ifMatch = ifNoneMatch().optional()) }
    }

    @Test
    fun aCustomPartCanSupplyAWildcardForAnAbsentHeader() = runTest {
        val defaulted = ifMatch().optional().transform({ it ?: EntityTags.Any }, { it })
        val part: Part<WriteConditions<EntityTags>, InRequest> = conditions(ifMatch = defaulted)
        assertTrue(part.docs.none { it.required })
        val endpoint = Endpoint(Method.PUT, "test", noContent()) { part }
        val app = routes(endpoint.server { fields ->
            assertEquals(EntityTags.Any, fields.ifMatch)
            assertTrue(fields.allowsWrite(current))
        })
        assertEquals(204, app(Request(Method.PUT, ["test"])).status.code)
    }

    @Test
    fun malformedTagsFailBeforeTheStoreEvenOnOptionalWrites() = runTest {
        val app = routes(optionalRoute(store(current)))
        val request = optional.encode(OptionalEdit(id, WriteConditions(null), body))
        for (name in ["If-Match", "If-None-Match"]) {
            val malformed = request.headers + (name to "\"v1\"") + (name to "broken")
            assertEquals(400, app(request.copy(headers = malformed)).status.code)
        }
        val guarded = routes(requiredRoute(store(current)))
        assertEquals(428, guarded(request).status.code)
        val mixed = request.headers + ("If-None-Match" to "broken")
        assertEquals(400, guarded(request.copy(headers = mixed)).status.code)
        assertEquals(0, calls)
    }

    @Test
    fun unmodifiedSinceOnlyParticipatesWithOneValidDateAndAKnownModificationTime() = runTest {
        val app = routes(optionalRoute(store(current)))
        val dated = optional.encode(OptionalEdit(id, WriteConditions(null, ifUnmodifiedSince = before), body))
        val name = "If-Unmodified-Since"
        val date = assertNotNull(dated.headers[name])
        assertEquals(412, app(dated).status.code)
        assertEquals(200, app(dated.copy(headers = dated.headers + (name to date))).status.code)
        assertEquals(200, app(dated.copy(headers = dated.headers.without(name) + (name to "yesterday"))).status.code)
        assertEquals(200, routes(optionalRoute(store(Validators(tag))))(dated).status.code)
    }
}
