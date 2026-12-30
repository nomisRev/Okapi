package http

import arrow.core.raise.context.raise
import arrow.core.raise.either
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class EndpointBuilderTest {
    @Test
    fun `a fluent GET needs no input and declares no errors`() = runTest {
        val existing = Endpoint(Method.GET, "health", case(Status.NoContent))
        val fluent = Endpoint.get("health").returns(Status.NoContent)
        val get: suspend () -> Status.NoContent = fluent.client(HttpClient(routes(existing.server { Status.NoContent })))
        assertEquals(Status.NoContent, get())
        assertEquals(existing.encode(Unit), fluent.encode(Unit))
        assertEquals(existing.describe(), fluent.describe())
        assertEquals(Response(Status.NoContent), routes(fluent.server { Status.NoContent })(existing.encode(Unit)))
    }

    @Test
    fun `a typed POST works across declarations in both directions`() = runTest {
        val conflict = case(Status.Conflict, json<String>())
        val existing = Endpoint(Method.POST, "v1/orders", created(json<Int>()), conflict) { json<Int>() }
        val fluent = Endpoint.post("v1/orders")
            .parameters { json<Int>() }
            .errors(conflict)
            .returns(created(json<Int>()))

        val oldServer = routes(existing.server { count -> if (count > 5) raise("sold out"); count + 1 })
        val newServer = routes(fluent.server { count -> if (count > 5) raise("sold out"); count + 1 })
        val oldClient = existing.client(HttpClient(newServer))
        val newClient = fluent.client(HttpClient(oldServer))
        for (count in [2, 6]) {
            assertEquals(existing.encode(count), fluent.encode(count))
            assertEquals(either<String, Int> { oldClient(count) }, either<String, Int> { newClient(count) })
        }
        assertEquals(3, either<String, Int> { newClient(2) }.getOrNull())
        assertEquals("sold out", either<String, Int> { newClient(6) }.leftOrNull())
        assertEquals(jsonResponse(Status.Created, "3"), newServer(fluent.encode(2)))
        assertEquals(jsonResponse(Status.Conflict, "\"sold out\""), oldServer(existing.encode(6)))
    }

    @Test
    fun `reusing a request builds its parameters once and keeps each response independent`() {
        var builds = 0
        val request = Endpoint.get("search").parameters {
            builds++
            Query.string("q")
        }
        val textSearch: Endpoint0<InputPresent, String, String> = request.returns(ok(text()))
        val probe: Endpoint1<InputPresent, String, Status.NotFound, Status.NoContent> = request.errors(Status.NotFound).returns(Status.NoContent)
        assertEquals(1, builds)
        assertEquals("/search?q=books", textSearch.encode("books").target())
        assertEquals("/search?q=books", probe.encode("books").target())
        assertEquals(emptyList(), textSearch.errorOutputs)
        assertEquals(Status.NotFound, probe.error1.cases.single().status)
    }

    @Test
    fun `returns checks status collisions and body restrictions at declaration time`() {
        assertFailsWith<IllegalStateException> {
            Endpoint.post("orders").errors(Status.Conflict).returns(Status.Conflict)
        }
        assertFailsWith<IllegalArgumentException> {
            Endpoint.get("health").returns(case(Status.NoContent, text()))
        }
    }
}
