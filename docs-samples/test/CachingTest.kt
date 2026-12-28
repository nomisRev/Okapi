package samples.caching

import http.*
import http.cache.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class CachingTest {
    @Test
    fun `a generated input combines a capture with conditions and an ordinary client can reuse bytes`() = runTest {
        var renders = 0
        var snapshots = 0
        val route = catalogueRoute { shop ->
            snapshots++
            Snapshot("v1") { renders++; shop }
        }
        val client = HttpClient(routes(route))
        val first = assertIs<Conditional.Found<String>>(catalogue.client(client)(Catalogue("flowers")))
        assertEquals("flowers", first.value)
        assertIs<Conditional.NotModified>(checkCatalogue(client, "flowers", first.metadata.validators))
        assertEquals(1, renders)
        val read = cachedCatalogue(client)
        repeat(2) { assertEquals("flowers", read("flowers")) }
        assertEquals("books", read("books"))
        assertEquals(3, renders)
        assertEquals(4, snapshots)
    }
}
