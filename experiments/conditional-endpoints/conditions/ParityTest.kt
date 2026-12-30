package fixed

import aggregate.Store
import arrow.core.raise.either
import http.*
import http.cache.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import products.NewProduct
import products.Product
import products.RenameError
import products.UpdateProduct

class ParityTest {
    private val id: Long = 1
    private val body = NewProduct("Split keyboard")
    private val current = Validators(EntityTag.strong("v1"), Instant.fromEpochSeconds(100))
    private val stale = "If-Unmodified-Since" to "Thu, 01 Jan 1970 00:01:39 GMT"
    private val match = "If-Match" to "\"v1\""
    private val veto = "If-None-Match" to "W/\"v1\""
    private val base = optional.encode(Edit(id, WriteConditions(), body))

    @Test
    fun fixedFieldsKeepTheirPresenceButTheSharedErrorsOverstateTheContract() {
        fun Endpoint<*, *, *>.headers() = input.docs.filter { it.location == In.Header }.associate { it.name to it.required }
        assertEquals(writes.change.headers(), required.headers())
        assertEquals(individual.edit.headers(), optional.headers())
        assertEquals(aggregate.optional.headers(), optional.headers())
        // The raw 428 below carries text. The declared error case has no body.
        for (endpoint in listOf(required, optional)) {
            val paths = openApi(ApiInfo("Products", "1"), [endpoint]).jsonObject.getValue("paths").jsonObject
            val put = paths.values.single().jsonObject.getValue("put").jsonObject
            val responses = put.getValue("responses").jsonObject
            assertFalse("content" in responses.getValue("428").jsonObject)
        }
    }

    @Test
    fun eachPolicyAgreesAcrossThreeWireImplementations() = runTest {
        var changes = 0
        fun result(name: String, allowed: Boolean): UpdateProduct {
            if (!allowed) return UpdateProduct.VersionMismatch
            changes++
            return UpdateProduct.Updated(Product(id, name, 2))
        }
        // Every request gets the same v1 snapshot. Only the successful path counts as a mutation.
        val store = Store { _, name, accepts -> result(name, accepts(current)) }
        val strict = listOf(
            writes.changeRoute { _, name, accepts -> result(name, accepts(1)) },
            aggregate.requiredRoute(store),
            requiredRoute(store),
        )
        val permissive = listOf(
            individual.editRoute { _, name, accepts -> result(name, accepts(1, current.lastModified)) },
            aggregate.optionalRoute(store),
            optionalRoute(store),
        )
        for (route in strict + permissive) {
            val app = routes(route)
            suspend fun check(code: Int, vararg fields: Pair<String, String>) {
                val before = changes
                val headers = fields.fold(base.headers) { all, field -> all + field }
                val response = app(base.copy(headers = headers))
                assertEquals(code, response.status.code, fields.toList().toString())
                assertEquals(before + if (code == 200) 1 else 0, changes)
                if (code == 428) assertTrue(response.headers["Content-Type"]?.startsWith("text/plain") == true)
            }
            check(200, match)
            check(200, match, stale)
            check(200, "If-Match" to "\"a,b\"", match)
            check(412, match, veto)
            check(412, "If-Match" to "W/\"v1\"")
            check(412, "If-Match" to "")
            check(400, "If-Match" to "bad")
            check(400, "If-None-Match" to "bad")
            check(400, match, "If-None-Match" to "bad")
            if (route in strict) {
                check(428)
                check(428, stale)
            } else {
                check(200)
                check(412, stale)
                check(200, stale, stale)
                check(200, "If-Unmodified-Since" to "broken")
                check(412, veto)
            }
        }
    }

    @Test
    fun theReadPartCanTurnABrokenConditionIntoPermission() = runTest {
        val readPartOnPut = Endpoint(Method.PUT, "unsafe", noContent()) { conditions() }
        var allowed = false
        val route = routes(readPartOnPut.server { input -> allowed = input.allowsWrite(current) })
        val request = readPartOnPut.encode(Conditions()).copy(headers = ["If-Match" to "broken"])
        assertEquals(204, route(request).status.code)
        assertTrue(allowed)
    }

    @Test
    fun fixedClientKeepsTheRequiredFieldAndTheStoreChecksUnderLock() = runTest {
        var product = Product(id, "Keyboard", 1)
        val lock = Mutex()
        val store = Store { key, name, accepts ->
            lock.withLock {
                val version = Validators(EntityTag.strong("v" + product.version))
                if (key != product.id || !accepts(version)) UpdateProduct.VersionMismatch
                else {
                    product = product.copy(name = name, version = product.version + 1)
                    UpdateProduct.Updated(product)
                }
            }
        }
        val rename = required.client(HttpClient(routes(requiredRoute(store))))
        val tag = assertNotNull(current.tag)
        val edit = Rename(id, RequiredMatch(EntityTags(tag)), body)
        assertEquals(2, either { rename(edit) }.getOrNull()?.version)
        assertEquals(RenameError.Mismatch, either { rename(edit) }.leftOrNull())
        val send = optional.client(HttpClient(routes(optionalRoute(store))))
        val unconditional = Edit(id, WriteConditions(), body)
        assertEquals(3, either { send(unconditional) }.getOrNull()?.version)
        assertEquals(3, product.version)
    }
}
