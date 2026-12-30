package journey

import arrow.core.raise.either
import http.*
import http.cache.*
import http.cache.experiment.ReadRequest
import http.cache.experiment.direct.valueClient
import http.cache.experiment.write.IfMatch
import kotlin.test.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import products.*
import versioned.adapted
import versioned.automatic
import writes.*

class VersionedWriteTest {
    private val id: Long = 1

    private class Shop(initial: Product) : Products, Changes {
        private val lock = Mutex()
        private var current = initial
        var reads = 0

        override suspend fun find(id: Long): Product? = lock.withLock {
            reads++
            current.takeIf { it.id == id }
        }

        override suspend fun rename(id: Long, name: String, expected: Int) = rename(id, name) { it == expected }

        override suspend fun rename(id: Long, name: String, accepts: (Int) -> Boolean): UpdateProduct =
            lock.withLock {
                if (current.id != id || !accepts(current.version)) UpdateProduct.VersionMismatch
                else {
                    current = current.copy(name = name, version = current.version + 1)
                    UpdateProduct.Updated(current)
                }
            }
    }

    @Test
    fun `a GET supplies the write tag and only successful writes invalidate the private cache`() = runTest {
        for (make in listOf(::readRoute, ::adapted, ::automatic)) {
            val store = Shop(Product(id, "Keyboard", 1))
            val http = HttpClient(routes(make(store), changeRoute(store))).with(cache())
            val inspect = getProduct.client(http)
            val read = getProduct.valueClient(http)
            val rename = change.client(http)

            val first = assertIs<Conditional.Found<Product>>(either { inspect(ReadRequest(id)) }.getOrNull())
            val tag = assertNotNull(first.metadata.validators.tag)
            assertFalse(tag.weak)
            assertEquals(first.value, either { read(id) }.getOrNull())
            assertEquals(1, store.reads)

            val edit = Change(id, IfMatch(tag), NewProduct("Split keyboard"))
            val updated = Product(id, "Split keyboard", 2)
            assertEquals(updated, either { rename(edit) }.getOrNull())
            assertEquals(updated, either { read(id) }.getOrNull())
            assertEquals(2, store.reads)

            val stale = edit.copy(body = NewProduct("Stale edit"))
            assertEquals(RenameError.Mismatch, either { rename(stale) }.leftOrNull())
            assertEquals(updated, either { read(id) }.getOrNull())
            assertEquals(2, store.reads)
            assertEquals(updated, store.find(id))
        }
    }

    @Test
    fun `existence alone allows a second update after the version has changed`() = runTest {
        val store = Shop(Product(id, "Keyboard", 1))
        val rename = change.client(HttpClient(routes(changeRoute(store))))
        val first = Change(id, IfMatch.Any, NewProduct("Left"))
        val second = first.copy(body = NewProduct("Right"))
        assertEquals(2, either { rename(first) }.getOrNull()?.version)
        assertEquals(3, either { rename(second) }.getOrNull()?.version)
        assertEquals(Product(id, "Right", 3), store.find(id))
    }
}
