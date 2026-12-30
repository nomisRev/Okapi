package fixed

import aggregate.Store
import arrow.core.raise.either
import http.*
import http.cache.*
import http.openapi.ApiInfo
import http.openapi.openApi
import kotlin.test.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import products.NewProduct
import products.Product
import products.RenameError
import products.UpdateProduct

class SpellingTest {
    private val id: Long = 1
    private val v1 = EntityTag.strong("v1")
    private val v2 = EntityTag.strong("v2")
    private val weak = EntityTag.weak("v1")
    private val body = NewProduct("Split keyboard")
    private val edit = Rename(id, RequiredMatch(v1), body)

    private class Shop : Store {
        private val lock = Mutex()
        var product = Product(1L, "Keyboard", 1)
            private set

        override suspend fun rename(id: Long, name: String, accepts: (Validators?) -> Boolean): UpdateProduct =
            lock.withLock {
                val current = Validators(EntityTag.strong("v" + product.version))
                if (id != product.id || !accepts(current)) UpdateProduct.VersionMismatch
                else {
                    product = product.copy(name = name, version = product.version + 1)
                    UpdateProduct.Updated(product)
                }
            }
    }

    @Test
    fun bothSpellingsProduceTheSameRequestAndContract() = runTest {
        val alternate = Rename(id, WriteConditions.matching(v1), body)
        assertEquals(edit, alternate)
        val info = ApiInfo("Products", "1")
        assertEquals(openApi(info, [required]), openApi(info, [modified]))
        assertEquals(required.encode(edit).headers, modified.encode(alternate).headers)
        val app = routes(requiredRoute(Shop()))
        val save = modified.client(HttpClient(app))
        assertEquals(2, either { save(alternate) }.getOrNull()?.version)
        val request = modified.encode(alternate)
        assertEquals(428, app(request.copy(headers = request.headers.without("If-Match"))).status.code)
    }

    @Test
    fun twoCandidatesPermitSuccessiveChangesAgainstDifferentRevisions() = runTest {
        for (candidates in [EntityTags.Any, EntityTags(v1, v2)]) {
            val store = Shop()
            val save = required.client(HttpClient(routes(requiredRoute(store))))
            val first = edit.copy(conditions = RequiredMatch(candidates))
            val second = first.copy(body = NewProduct("Another keyboard"))
            assertEquals(2, either { save(first) }.getOrNull()?.version)
            assertEquals(3, either { save(second) }.getOrNull()?.version)
            assertEquals("Another keyboard", store.product.name)
        }
    }

    @Test
    fun theEditorCanRequireOneDistinctStrongCandidateWithoutChangingTheCodec() = runTest {
        val store = Shop()
        val save = required.client(HttpClient(routes(singleRevisionRoute(store))))
        for (candidates in [EntityTags.Any, EntityTags(v1, v2)]) {
            val request = edit.copy(conditions = RequiredMatch(candidates))
            assertEquals(RenameError.Invalid, either { save(request) }.leftOrNull())
        }
        val veto = RequiredMatch(EntityTags(v1), ifNoneMatch = EntityTags(weak))
        for (condition in [RequiredMatch(weak), RequiredMatch(v2), RequiredMatch(EntityTags.None), veto]) {
            assertEquals(RenameError.Mismatch, either { save(edit.copy(conditions = condition)) }.leftOrNull())
        }
        assertEquals(1, store.product.version)
        val repeated = edit.copy(conditions = RequiredMatch(EntityTags(v1, weak, v1)))
        assertEquals(2, either { save(repeated) }.getOrNull()?.version)
        assertEquals(RenameError.Mismatch, either { save(edit) }.leftOrNull())
        assertEquals(2, store.product.version)
    }
}
